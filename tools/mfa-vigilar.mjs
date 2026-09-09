/**
 * Vigila los factores de una cuenta y avisa cuando cambian.
 *
 *   node mfa-vigilar.mjs <correo>
 *
 * Sirve para situar en el tiempo una inscripcion que se guarda y desaparece sola: consulta
 * el servidor cada pocos segundos e imprime una linea SOLO cuando el numero de factores
 * cambia. Correlacionando esas marcas con lo que hace el usuario en pantalla se ve quien
 * crea el factor y quien lo borra.
 */

import { initializeApp, cert } from 'firebase-admin/app';
import { cargarCredenciales } from './credenciales.mjs';

const correo = process.argv[2];
if (!correo) {
  console.error('Uso: node mfa-vigilar.mjs <correo>');
  process.exit(1);
}

const INTERVALO_MS = 3000;

const credenciales = cargarCredenciales();
const app = initializeApp({
  credential: cert(credenciales),
  projectId: credenciales.project_id,
});

async function consultar() {
  const token = await app.options.credential.getAccessToken();
  const respuesta = await fetch(
    `https://identitytoolkit.googleapis.com/v1/projects/${credenciales.project_id}/accounts:lookup`,
    {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token.access_token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({ email: [correo] }),
    },
  );
  if (!respuesta.ok) throw new Error(`HTTP ${respuesta.status}`);
  const usuario = (await respuesta.json()).users?.[0];
  return {
    factores: usuario?.mfaInfo ?? [],
    validSince: usuario?.validSince ?? null,
  };
}

function hora() {
  return new Date().toLocaleTimeString('es-PE', { hour12: false });
}

function huella(estado) {
  const ids = estado.factores.map((f) => f.mfaEnrollmentId ?? '?').join(',');
  return `${estado.factores.length}|${ids}|${estado.validSince}`;
}

console.log(`Vigilando ${correo} cada ${INTERVALO_MS / 1000} s. Ctrl+C para parar.`);

let anterior = null;

// eslint-disable-next-line no-constant-condition
while (true) {
  try {
    const estado = await consultar();
    const actual = huella(estado);

    if (actual !== anterior) {
      const detalle =
        estado.factores.length === 0
          ? 'sin factores'
          : estado.factores
              .map((f) => `${f.mfaEnrollmentId} (${f.displayName ?? 'sin nombre'})`)
              .join(' | ');
      // La primera lectura no es un cambio: es el punto de partida.
      const etiqueta = anterior === null ? 'ESTADO INICIAL' : 'CAMBIO';
      console.log(`${hora()}  ${etiqueta}: ${estado.factores.length} factor(es) — ${detalle}`);
      anterior = actual;
    }
  } catch (e) {
    console.log(`${hora()}  error al consultar: ${e.message}`);
  }
  await new Promise((r) => setTimeout(r, INTERVALO_MS));
}
