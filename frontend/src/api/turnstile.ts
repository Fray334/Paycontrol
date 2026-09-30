/**
 * Turnstile: el CAPTCHA de Cloudflare que el backend exige en las operaciones sensibles
 * (registrar una solicitud y subir facturas) mediante la cabecera `X-Turnstile-Token`.
 *
 * El widget se ejecuta bajo demanda y permanece invisible salvo que Cloudflare decida pedir
 * interaccion: no tiene sentido plantarle una casilla a quien ya paso por contrasena y
 * segundo factor. Solo aparece ante trafico que el propio Cloudflare considera sospechoso.
 *
 * Cada token sirve para UN envio y caduca a los pocos minutos, asi que se pide uno nuevo en
 * cada operacion en lugar de guardarlo al montar el formulario.
 *
 * La site key es publica por definicion —viaja en el bundle— y no autoriza nada: la
 * validacion real la hace el backend contra la clave secreta, que nunca sale del servidor.
 */

const SITE_KEY = import.meta.env.VITE_TURNSTILE_SITE_KEY as string | undefined;

/**
 * Sin site key no se pide token y el envio sale sin la cabecera. Es el modo de desarrollo
 * descrito en el README (`TURNSTILE_ENABLED=false`); si el backend la exige, respondera 400
 * con un mensaje claro en vez de fallar de forma silenciosa.
 */
export const turnstileConfigurado = Boolean(SITE_KEY);

/** Falla propia del CAPTCHA, para distinguirla de un rechazo de negocio del backend. */
export class ErrorTurnstile extends Error {
  constructor(mensaje: string) {
    super(mensaje);
    this.name = 'ErrorTurnstile';
  }
}

interface OpcionesWidget {
  sitekey: string;
  callback: (token: string) => void;
  'error-callback': (codigo?: string) => void;
  'timeout-callback': () => void;
  'expired-callback': () => void;
  /** Cloudflare va a pedir interaccion (la casilla): se enseña el marco. */
  'before-interactive-callback': () => void;
  /** La interaccion termino: se quita el marco. */
  'after-interactive-callback': () => void;
  execution: 'execute';
  appearance: 'interaction-only';
  retry: 'never';
}

interface ApiTurnstile {
  render(contenedor: HTMLElement, opciones: OpcionesWidget): string;
  execute(id: string): void;
  reset(id: string): void;
}

const NOMBRE_CALLBACK = 'alCargarTurnstile';
const URL_SCRIPT =
  `https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit&onload=${NOMBRE_CALLBACK}`;

/** Margen amplio: cubre un reto interactivo real sin dejar el boton girando para siempre. */
const ESPERA_MAXIMA_MS = 60_000;

let carga: Promise<ApiTurnstile> | null = null;
let widgetId: string | null = null;

/** Resolutores del token en curso. Los envios se serializan, asi que solo hay uno a la vez. */
let enCurso: { entregar: (token: string) => void; fallar: (e: ErrorTurnstile) => void } | null = null;

function cargarScript(): Promise<ApiTurnstile> {
  if (carga) return carga;

  carga = new Promise<ApiTurnstile>((resolver, rechazar) => {
    const global = window as unknown as Record<string, unknown> & { turnstile?: ApiTurnstile };

    global[NOMBRE_CALLBACK] = () => {
      if (global.turnstile) resolver(global.turnstile);
      else rechazar(new ErrorTurnstile('Turnstile se cargo incompleto.'));
    };

    const script = document.createElement('script');
    script.src = URL_SCRIPT;
    script.async = true;
    // Un bloqueador de anuncios o un proxy corporativo puede tumbar esta carga. Conviene
    // decirlo con esas palabras: el usuario no puede adivinar que le falta un script.
    script.onerror = () => {
      carga = null;
      rechazar(
        new ErrorTurnstile(
          'No se pudo cargar la verificación antibot. Puede estar bloqueada por una extensión del navegador o por la red.',
        ),
      );
    };
    document.head.appendChild(script);
  });

  return carga;
}

function crearWidget(api: ApiTurnstile): string {
  const contenedor = document.createElement('div');
  contenedor.className = 'turnstile-contenedor';
  document.body.appendChild(contenedor);
  const marco = (visible: boolean) => contenedor.classList.toggle('interactivo', visible);

  return api.render(contenedor, {
    'before-interactive-callback': () => marco(true),
    'after-interactive-callback': () => marco(false),
    sitekey: SITE_KEY!,
    execution: 'execute',
    appearance: 'interaction-only',
    // Reintentar solo se traduce en un boton girando: es mejor devolver el control y dejar
    // que la persona vuelva a pulsar Enviar.
    retry: 'never',
    callback: (token) => {
      enCurso?.entregar(token);
      enCurso = null;
    },
    'error-callback': () => {
      enCurso?.fallar(new ErrorTurnstile('La verificación antibot falló. Inténtelo de nuevo.'));
      enCurso = null;
    },
    'timeout-callback': () => {
      enCurso?.fallar(new ErrorTurnstile('La verificación antibot caducó. Inténtelo de nuevo.'));
      enCurso = null;
    },
    'expired-callback': () => {
      enCurso?.fallar(new ErrorTurnstile('La verificación antibot caducó. Inténtelo de nuevo.'));
      enCurso = null;
    },
  });
}

/**
 * Devuelve un token recien emitido, o `undefined` si no hay site key configurada.
 *
 * @throws ErrorTurnstile si el script no carga o el reto no se completa.
 */
export async function obtenerTokenTurnstile(): Promise<string | undefined> {
  if (!SITE_KEY) return undefined;

  const api = await cargarScript();

  if (widgetId === null) {
    widgetId = crearWidget(api);
  } else {
    // El widget conserva el token anterior, ya gastado. Sin reset, `execute` no vuelve a
    // llamar al callback y la promesa se quedaria colgada hasta el tiempo maximo.
    api.reset(widgetId);
  }

  return new Promise<string>((resolver, rechazar) => {
    const temporizador = window.setTimeout(() => {
      enCurso = null;
      rechazar(new ErrorTurnstile('La verificación antibot no respondió a tiempo.'));
    }, ESPERA_MAXIMA_MS);

    enCurso = {
      entregar: (token) => {
        window.clearTimeout(temporizador);
        resolver(token);
      },
      fallar: (e) => {
        window.clearTimeout(temporizador);
        rechazar(e);
      },
    };

    api.execute(widgetId!);
  });
}
