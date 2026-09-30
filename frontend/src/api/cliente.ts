/**
 * Cliente HTTP contra el backend propio.
 *
 * Es el UNICO punto por el que la aplicacion habla con el exterior. No existe ninguna
 * llamada directa a Microsoft, a SharePoint ni a Gemini: el navegador no conoce esas URLs
 * ni sus credenciales. Es la respuesta al hallazgo del informe de seguridad sobre endpoints
 * y firmas expuestos en el codigo del cliente.
 */

import { auth } from '../firebase';
import { verificarSesion } from './sesionVerificada';

const BASE = import.meta.env.VITE_API_URL || '';

/** Error de negocio o de validacion devuelto por el backend. */
export class ErrorApi extends Error {
  constructor(
    readonly estado: number,
    readonly codigo: string,
    mensaje: string,
    /** Motivo concreto del rechazo. Lo emite el backend en los 401. */
    readonly motivo?: string,
    readonly campos?: Record<string, string>,
    readonly datos?: unknown,
  ) {
    super(mensaje);
    this.name = 'ErrorApi';
  }

  get esBloqueo(): boolean {
    return this.codigo === 'usuario_bloqueado';
  }

  get esSesionInvalida(): boolean {
    return this.estado === 401;
  }
}

interface Opciones {
  metodo?: 'GET' | 'POST' | 'PATCH' | 'DELETE';
  cuerpo?: unknown;
  /** Token de Turnstile, exigido por el backend en las operaciones sensibles. */
  turnstile?: string;
  /**
   * Clave del intento de registro. Se repite en los reintentos del mismo formulario: si el primer
   * envio llego a registrarse aunque la respuesta se perdiera (un corte de 100 s en Cloudflare),
   * el servidor devuelve ese registro en lugar de crear otro.
   */
  idempotencia?: string;
  /** Cuerpo multipart ya construido; excluye a `cuerpo`. */
  formulario?: FormData;
  senal?: AbortSignal;
}

async function cabeceraAutorizacion(): Promise<Record<string, string>> {
  const usuario = auth.currentUser;
  if (!usuario) {
    return {};
  }
  // getIdToken renueva solo cuando el token esta a punto de expirar, asi que llamarlo en
  // cada peticion no supone una ida y vuelta adicional.
  const token = await usuario.getIdToken();
  return { Authorization: `Bearer ${token}` };
}

/**
 * Peticion al backend. Si la sesion aun no paso Turnstile (motivo `humano_no_verificado`, ver
 * docs/specs/captcha-acceso.md), la verifica sin molestar y repite la peticion una sola vez.
 */
export async function peticion<T>(ruta: string, opciones: Opciones = {}): Promise<T> {
  try {
    return await peticionUnaVez<T>(ruta, opciones);
  } catch (e) {
    if (!(e instanceof ErrorApi) || e.estado !== 401 || e.motivo !== 'humano_no_verificado') throw e;
    await verificarSesion((token) =>
      peticionUnaVez<void>('/api/v1/sesion/verificar', { metodo: 'POST', turnstile: token }),
    );
    return peticionUnaVez<T>(ruta, opciones);
  }
}

async function peticionUnaVez<T>(ruta: string, opciones: Opciones = {}): Promise<T> {
  const { metodo = 'GET', cuerpo, turnstile, idempotencia, formulario, senal } = opciones;

  const cabeceras: Record<string, string> = {
    ...(await cabeceraAutorizacion()),
  };
  if (turnstile) {
    cabeceras['X-Turnstile-Token'] = turnstile;
  }
  if (idempotencia) {
    cabeceras['X-Idempotency-Key'] = idempotencia;
  }
  if (cuerpo !== undefined && !formulario) {
    cabeceras['Content-Type'] = 'application/json';
  }

  let respuesta: Response;
  try {
    respuesta = await fetch(`${BASE}${ruta}`, {
      method: metodo,
      headers: cabeceras,
      body: formulario ?? (cuerpo !== undefined ? JSON.stringify(cuerpo) : undefined),
      signal: senal,
    });
  } catch (e) {
    if ((e as Error).name === 'AbortError') {
      throw e;
    }
    throw new ErrorApi(0, 'sin_conexion', 'No se pudo contactar con el servidor.');
  }

  if (respuesta.status === 204) {
    return undefined as T;
  }

  const tipo = respuesta.headers.get('content-type') ?? '';
  const carga = tipo.includes('application/json') ? await respuesta.json() : await respuesta.text();

  if (!respuesta.ok) {
    const detalle = typeof carga === 'object' && carga !== null ? (carga as Record<string, unknown>) : {};
    throw new ErrorApi(
      respuesta.status,
      String(detalle.error ?? `http_${respuesta.status}`),
      String(detalle.mensaje ?? mensajePorDefecto(respuesta.status)),
      detalle.motivo as string | undefined,
      detalle.campos as Record<string, string> | undefined,
      detalle.estado ?? detalle,
    );
  }

  return carga as T;
}

function mensajePorDefecto(estado: number): string {
  switch (estado) {
    case 401:
      return 'Su sesión expiró. Vuelva a iniciar sesión.';
    case 403:
      return 'No tiene permisos para esta operación.';
    case 413:
      return 'Los archivos pesan demasiado para un solo envío (máximo 80 MB en total).';
    case 429:
      return 'Demasiadas solicitudes. Espere unos segundos.';
    case 504:
    case 524:
      // 524 es el corte de Cloudflare a los 100 s. El servidor puede haber terminado igual.
      return 'La operación tardó más de lo que permite la conexión y no llegó la respuesta. Revise el historial antes de repetirla; si la repite desde el mismo formulario, no se duplica.';
    case 502:
      return 'El servicio no está disponible en este momento.';
    default:
      return 'Ocurrió un problema al procesar la solicitud.';
  }
}

/**
 * Descarga binaria autenticada.
 *
 * No se puede usar un `<a href>` normal: el backend exige la cabecera Authorization y una
 * etiqueta de enlace no la lleva. Se trae el archivo como blob y se abre desde memoria, de modo
 * que la URL del documento nunca queda expuesta ni funciona sin sesion.
 */
export async function descargar(ruta: string): Promise<Blob> {
  const respuesta = await fetch(`${BASE}${ruta}`, {
    headers: await cabeceraAutorizacion(),
  });
  if (!respuesta.ok) {
    throw new ErrorApi(
      respuesta.status,
      'descarga_fallida',
      respuesta.status === 404
        ? 'El documento ya no está disponible.'
        : 'No se pudo obtener el documento.',
    );
  }
  return respuesta.blob();
}

export const api = {
  get: <T>(ruta: string, senal?: AbortSignal) => peticion<T>(ruta, { senal }),
  descargar,
  post: <T>(ruta: string, cuerpo?: unknown, turnstile?: string, idempotencia?: string) =>
    peticion<T>(ruta, { metodo: 'POST', cuerpo, turnstile, idempotencia }),
  subir: <T>(ruta: string, formulario: FormData, turnstile?: string, idempotencia?: string) =>
    peticion<T>(ruta, { metodo: 'POST', formulario, turnstile, idempotencia }),
  borrar: <T>(ruta: string) => peticion<T>(ruta, { metodo: 'DELETE' }),
};
