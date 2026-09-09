/**
 * Consulta directa a Identity Toolkit para ver los factores tal cual los guarda el servidor.
 *
 *   node mfa-crudo.mjs <correo>
 *
 * Existe porque el Admin SDK normaliza el registro del usuario y puede omitir factores que
 * el servidor si tiene. Cuando el cliente recibe `auth/invalid-mfa-enrollment-id`, lo unico
 * que zanja la duda es el `mfaEnrollmentId` original.
 *
 * Imprime solo los campos de MFA: nunca el hash de contrasena ni los proveedores.
 */

import { initializeApp, cert, applicationDefault } from 'firebase-admin/app';
import { cargarCredenciales } from './credenciales.mjs';

const correo = process.argv[2];
if (!correo) {
  console.error('Uso: node mfa-crudo.mjs <correo>');
  process.exit(1);
}

const credenciales = cargarCredenciales();
const app = initializeApp({
  credential: credenciales ? cert(credenciales) : applicationDefault(),
  projectId: credenciales.project_id,
});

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

if (!respuesta.ok) {
  console.error(`HTTP ${respuesta.status}`, await respuesta.text());
  process.exit(1);
}

const datos = await respuesta.json();
const usuario = datos.users?.[0];

if (!usuario) {
  console.error(`No existe ninguna cuenta con el correo ${correo}`);
  process.exit(1);
}

console.log(`Cuenta:   ${usuario.email}`);
console.log(`  uid:    ${usuario.localId}`);
console.log(`  verificado: ${usuario.emailVerified ? 'si' : 'NO'}`);
console.log(`  validSince: ${usuario.validSince ?? '—'}`);
console.log();
console.log('mfaInfo tal como lo devuelve el servidor:');
console.log(JSON.stringify(usuario.mfaInfo ?? [], null, 2));
