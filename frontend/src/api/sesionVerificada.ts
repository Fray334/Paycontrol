/**
 * Verificacion de la sesion con Turnstile (docs/specs/captcha-acceso.md).
 *
 * El acceso va directo a Firebase, asi que el backend no sirve datos a una sesion que no paso el
 * captcha. El token se pide al pulsar «Ingresar» (antes de enviar la contraseña) y se entrega aqui
 * cuando el backend lo reclama, tras la contraseña y el segundo factor. Si para entonces caduco, o
 * la sesion venia de antes, se pide otro: invisible salvo que Cloudflare sospeche.
 */

import { obtenerTokenTurnstile } from './turnstile';

/** Los tokens de Turnstile caducan a los 300 s; se usa con margen. */
const VIGENCIA_MS = 240_000;

let guardado: { token: string; momento: number } | null = null;
let enCurso: Promise<void> | null = null;

/** Lo llama la pantalla de acceso con el token obtenido al pulsar «Ingresar». */
export function guardarTokenDeAcceso(token: string | undefined): void {
  guardado = token ? { token, momento: Date.now() } : null;
}

/**
 * Verifica la sesion actual. Varias peticiones que fallen a la vez comparten una sola verificacion.
 *
 * @param enviar hace el POST con el token; lo pone el cliente HTTP para no depender de el en ciclo.
 */
export function verificarSesion(enviar: (token: string | undefined) => Promise<void>): Promise<void> {
  if (!enCurso) {
    enCurso = (async () => {
      try {
        const previo = guardado && Date.now() - guardado.momento < VIGENCIA_MS ? guardado.token : undefined;
        // Cada token sirve una vez: se consume aunque falle.
        guardado = null;
        await enviar(previo ?? (await obtenerTokenTurnstile()));
      } finally {
        enCurso = null;
      }
    })();
  }
  return enCurso;
}
