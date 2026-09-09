/**
 * Consulta los registros de auditoria de Google Cloud para el servicio de identidad.
 *
 *   node auditoria.mjs [minutos]
 *
 * Responde a la pregunta que ninguna otra herramienta puede responder: QUIEN modifico la
 * cuenta. Si el autor es una cuenta de servicio, el cambio viene de un backend; si es una
 * IP de cliente, del navegador.
 *
 * Requiere que la cuenta de servicio tenga el rol "Visualizador de registros"
 * (roles/logging.viewer) en el proyecto.
 */

import { initializeApp, cert } from 'firebase-admin/app';
import { cargarCredenciales } from './credenciales.mjs';

const minutos = Number(process.argv[2] ?? 120);

const credenciales = cargarCredenciales();
const app = initializeApp({ credential: cert(credenciales), projectId: credenciales.project_id });

const desde = new Date(Date.now() - minutos * 60_000).toISOString();

const filtro = [
  `timestamp >= "${desde}"`,
  '(protoPayload.serviceName="identitytoolkit.googleapis.com"',
  ' OR resource.type="identitytoolkit_project"',
  ' OR protoPayload.serviceName="identitytoolkit.googleapis.com")',
].join('\n');

const token = await app.options.credential.getAccessToken();

const respuesta = await fetch('https://logging.googleapis.com/v2/entries:list', {
  method: 'POST',
  headers: {
    Authorization: `Bearer ${token.access_token}`,
    'Content-Type': 'application/json',
  },
  body: JSON.stringify({
    resourceNames: [`projects/${credenciales.project_id}`],
    filter: filtro,
    orderBy: 'timestamp desc',
    pageSize: 50,
  }),
});

const datos = await respuesta.json();

if (!respuesta.ok) {
  console.error(`HTTP ${respuesta.status}`);
  console.error(JSON.stringify(datos.error ?? datos, null, 2));
  if (JSON.stringify(datos).includes('PERMISSION_DENIED')) {
    console.error('\nLa cuenta de servicio necesita el rol "Visualizador de registros".');
    console.error('Consola de Google Cloud → IAM → busque la cuenta');
    console.error(`  ${credenciales.client_email}`);
    console.error('→ Editar → Agregar rol → "Visualizador de registros" (roles/logging.viewer).');
  }
  process.exit(1);
}

const entradas = datos.entries ?? [];
if (entradas.length === 0) {
  console.log(`Sin registros de identidad en los ultimos ${minutos} minutos.`);
  console.log('Los registros de acceso a datos vienen desactivados de fabrica; puede que haya');
  console.log('que habilitarlos en IAM → Registros de auditoria → Identity Toolkit API.');
  process.exit(0);
}

console.log(`${entradas.length} registro(s) en los ultimos ${minutos} minutos:\n`);
for (const e of entradas) {
  const p = e.protoPayload ?? {};
  console.log(`${e.timestamp}  ${p.methodName ?? '(sin metodo)'}`);
  console.log(`   autor: ${p.authenticationInfo?.principalEmail ?? '(anonimo)'}`);
  console.log(`   origen: ${p.requestMetadata?.callerIp ?? '—'}`);
  if (p.request) {
    console.log(`   peticion: ${JSON.stringify(p.request).slice(0, 300)}`);
  }
  console.log();
}
