/**
 * Inscribe un segundo factor TEMPORAL en una cuenta real y vigila si sobrevive.
 *
 *   node diagnostico-cuenta.mjs <correo>
 *
 * Para que sirve: separa "el problema es la cuenta" de "el problema es el navegador". Todo
 * ocurre desde Node, sin navegador ni extensiones de por medio. Si el factor sobrevive
 * aqui pero muere cuando el usuario entra por la web, el culpable esta en el navegador.
 *
 * No necesita la contrasena del usuario: usa un token personalizado firmado con la cuenta
 * de servicio. Al terminar BORRA el factor que creo, de modo que la cuenta queda como
 * estaba: el secreto solo lo conocia este script y no serviria de nada al usuario.
 */

import { createHmac } from 'node:crypto';
import { initializeApp, cert } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { cargarCredenciales } from './credenciales.mjs';

const correo = process.argv[2];
const CLAVE_WEB = process.argv[3];

if (!correo || !CLAVE_WEB) {
  console.error('Uso: node diagnostico-cuenta.mjs <correo> <VITE_FIREBASE_API_KEY>');
  process.exit(1);
}

const credenciales = cargarCredenciales();
const app = initializeApp({ credential: cert(credenciales), projectId: credenciales.project_id });
const auth = getAuth();

const ALFABETO = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

function base32ABytes(texto) {
  let bits = '';
  for (const caracter of texto.replace(/=+$/, '').toUpperCase()) {
    const indice = ALFABETO.indexOf(caracter);
    if (indice === -1) continue;
    bits += indice.toString(2).padStart(5, '0');
  }
  const bytes = [];
  for (let i = 0; i + 8 <= bits.length; i += 8) bytes.push(parseInt(bits.slice(i, i + 8), 2));
  return Buffer.from(bytes);
}

function codigoTotp(secretoBase32) {
  const contador = Math.floor(Date.now() / 1000 / 30);
  const buffer = Buffer.alloc(8);
  buffer.writeBigUInt64BE(BigInt(contador));
  const hmac = createHmac('sha1', base32ABytes(secretoBase32)).update(buffer).digest();
  const d = hmac[hmac.length - 1] & 0x0f;
  const valor =
    ((hmac[d] & 0x7f) << 24) | ((hmac[d + 1] & 0xff) << 16) | ((hmac[d + 2] & 0xff) << 8) | (hmac[d + 3] & 0xff);
  return String(valor % 1_000_000).padStart(6, '0');
}

async function identityToolkit(version, ruta, cuerpo) {
  const respuesta = await fetch(
    `https://identitytoolkit.googleapis.com/${version}/accounts${ruta}?key=${CLAVE_WEB}`,
    { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(cuerpo) },
  );
  const datos = await respuesta.json();
  if (!respuesta.ok) throw new Error(`${ruta} → ${JSON.stringify(datos.error ?? datos)}`);
  return datos;
}

async function factores(uid) {
  const token = await app.options.credential.getAccessToken();
  const respuesta = await fetch(
    `https://identitytoolkit.googleapis.com/v1/projects/${credenciales.project_id}/accounts:lookup`,
    {
      method: 'POST',
      headers: { Authorization: `Bearer ${token.access_token}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ localId: [uid] }),
    },
  );
  return (await respuesta.json()).users?.[0]?.mfaInfo ?? [];
}

const esperar = (ms) => new Promise((r) => setTimeout(r, ms));
const hora = () => new Date().toLocaleTimeString('es-PE', { hour12: false });

let usuario = null;
let huboFactor = false;

try {
  usuario = await auth.getUserByEmail(correo);
  console.log(`Cuenta: ${correo} (uid ${usuario.uid})`);

  const previos = await factores(usuario.uid);
  if (previos.length > 0) {
    console.error(`\nLa cuenta ya tiene ${previos.length} factor(es). Borrelos antes:`);
    console.error(`  node mfa.mjs limpiar ${correo}`);
    process.exit(1);
  }

  console.log('\n1. Se firma un token personalizado y se canjea por una sesion...');
  const personalizado = await auth.createCustomToken(usuario.uid);
  const sesion = await identityToolkit('v1', ':signInWithCustomToken', {
    token: personalizado,
    returnSecureToken: true,
  });
  const idToken = sesion.idToken;
  console.log('   sesion obtenida sin contrasena y sin navegador.');

  console.log('2. Se inscribe un segundo factor temporal...');
  const inicio = await identityToolkit('v2', '/mfaEnrollment:start', { idToken, totpEnrollmentInfo: {} });
  const secreto = inicio.totpSessionInfo.sharedSecretKey;
  await identityToolkit('v2', '/mfaEnrollment:finalize', {
    idToken,
    displayName: 'Diagnostico temporal',
    totpVerificationInfo: {
      sessionInfo: inicio.totpSessionInfo.sessionInfo,
      verificationCode: codigoTotp(secreto),
    },
  });
  huboFactor = true;
  console.log(`   ${hora()}  factor inscrito.`);

  console.log('\n3. Vigilancia durante 2 minutos (sin tocar el navegador):');
  for (let i = 1; i <= 24; i++) {
    await esperar(5000);
    const ahora = await factores(usuario.uid);
    if (ahora.length === 0) {
      console.log(`   ${hora()}  +${i * 5} s: DESAPARECIO`);
      console.log('\n   >>> El factor muere sin que el navegador intervenga.');
      console.log('   >>> El problema esta en la cuenta o en el proyecto, no en la aplicacion.');
      huboFactor = false;
      break;
    }
    if (i % 4 === 0) console.log(`   ${hora()}  +${i * 5} s: sigue vivo`);
  }

  if (huboFactor) {
    console.log('\n   >>> El factor SOBREVIVE dos minutos sin navegador.');
    console.log('   >>> La cuenta esta sana: el borrado lo provoca algo del entorno del navegador.');
  }
} catch (e) {
  console.error('\nFALLO:', e.message);
} finally {
  if (usuario && huboFactor) {
    await auth.updateUser(usuario.uid, { multiFactor: { enrolledFactors: null } });
    console.log('\nFactor temporal eliminado: la cuenta queda como estaba.');
  }
}
