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

/** Segundos que faltan para que la aplicacion de autenticacion muestre el siguiente codigo. */
export function segundosParaElSiguiente(): number {
  return 30 - (Math.floor(Date.now() / 1000) % 30);
}
