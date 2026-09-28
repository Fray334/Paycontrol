/**
 * Memoria de codigos TOTP ya utilizados en esta pestana.
 *
 * Un codigo TOTP sirve UNA sola vez: el servidor lo rechaza en cuanto se ha consumido. El
 * momento mas expuesto es el salto de inscribir a entrar, porque ocurre en segundos y la
 * aplicacion de autenticacion sigue mostrando el mismo numero que se acaba de usar. Sin
 * esta memoria, el usuario lo reescribe, el servidor lo rechaza y el fallo parece del
 * sistema.
 *
 * Se guarda en `sessionStorage` para que sobreviva al cierre de sesion y al cambio de
 * pantalla, pero no a cerrar la pestana. Nunca se guarda el secreto: solo el numero ya
 * gastado, que por definicion ya no vale para nada.
 */

const CLAVE = 'paycontrol.codigosUsados';

/**
 * Con `adjacentIntervals: 5` el servidor acepta codigos de hasta dos minutos y medio antes
 * o despues. Se recuerda algo mas que esa ventana para no dar por bueno un numero que el
 * servidor todavia consideraria repetido.
 */
const VIGENCIA_MS = 5 * 60 * 1000;

interface Registro {
  codigo: string;
  momento: number;
}

function leer(): Registro[] {
  try {
    const bruto = sessionStorage.getItem(CLAVE);
    if (!bruto) return [];
    const datos: unknown = JSON.parse(bruto);
    if (!Array.isArray(datos)) return [];
    const limite = Date.now() - VIGENCIA_MS;
    return datos.filter(
      (r): r is Registro =>
        typeof r?.codigo === 'string' && typeof r?.momento === 'number' && r.momento > limite,
    );
  } catch {
    // Un almacenamiento no disponible o corrupto no debe impedir el acceso.
    return [];
  }
}

/** Anota un codigo como gastado. */
export function registrarCodigo(codigo: string): void {
  try {
    const registros = [...leer(), { codigo, momento: Date.now() }];
    sessionStorage.setItem(CLAVE, JSON.stringify(registros));
  } catch {
    // Sin almacenamiento se pierde la ayuda, no el acceso.
  }
}

/** Indica si el codigo ya se uso hace poco. */
export function codigoYaUsado(codigo: string): boolean {
  return leer().some((r) => r.codigo === codigo);
}

/**
 * Diferencia entre la hora del servidor y la de este equipo, en milisegundos.
 *
 * El telefono cambia de codigo con la hora de la red; si el reloj del equipo va desfasado, un
 * contador hecho con `Date.now()` no coincide con la aplicacion (el 28/09/2026 el equipo de
 * pruebas iba 7 s atrasado). Los servidores en la nube sincronizan su hora, asi que se usa la
 * del backend.
 */
let desfaseMs = 0;

/** Pide la hora al servidor una vez. Si falla, el contador sigue con la del equipo. */
export async function ajustarReloj(): Promise<void> {
  try {
    const antes = Date.now();
    const r = await fetch(`${import.meta.env.VITE_API_URL || ''}/api/v1/publico/estado`);
    const despues = Date.now();
    const { ahora } = (await r.json()) as { ahora?: number };
    // Se compara con el punto medio del viaje: la hora del servidor se tomo mas o menos ahi.
    if (typeof ahora === 'number') desfaseMs = ahora - (antes + despues) / 2;
  } catch {
    // Sin servidor no hay acceso de todas formas; el contador no es lo importante.
  }
}

/** Segundos que el reloj de este equipo va adelantado (positivo) o atrasado (negativo). */
export function desfaseDelEquipo(): number {
  return Math.round(-desfaseMs / 1000);
}

/** Segundos que faltan para que la aplicacion de autenticacion muestre el siguiente codigo. */
export function segundosParaElSiguiente(): number {
  return 30 - (Math.floor((Date.now() + desfaseMs) / 1000) % 30);
}
