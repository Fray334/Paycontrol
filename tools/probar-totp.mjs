/**
 * Reproduce el ciclo completo de TOTP contra Identity Platform con una cuenta desechable.
 *
 * Crea el usuario, inscribe el segundo factor por REST, comprueba si el factor persiste,
 * espera y vuelve a comprobar, intenta un acceso con segundo factor y borra la cuenta.
 *
 * Objetivo: separar "el proyecto no retiene las inscripciones" de "la cuenta del usuario
 * esta en mal estado".
 */

import { createHmac } from 'node:crypto';
import { initializeApp, cert } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { cargarCredenciales } from './credenciales.mjs';

const CLAVE_WEB = process.argv[2];
if (!CLAVE_WEB) {
  console.error('Uso: node reproducir-totp.mjs <VITE_FIREBASE_API_KEY>');
  process.exit(1);
}

const credenciales = cargarCredenciales();
const app = initializeApp({ credential: cert(credenciales), projectId: credenciales.project_id });
const auth = getAuth();

// El dominio se puede fijar para comprobar si el corporativo se comporta distinto.
const dominio = process.argv[3] ?? 'example.com';
const correo = `prueba-mfa-${Date.now()}@${dominio}`;
const contrasena = `Pc-${Math.random().toString(36).slice(2)}-${Math.random().toString(36).slice(2)}`;

// --------------------------------------------------------------------------- TOTP

const ALFABETO = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

function base32ABytes(texto) {
  let bits = '';
  for (const caracter of texto.replace(/=+$/, '').toUpperCase()) {
    const indice = ALFABETO.indexOf(caracter);
    if (indice === -1) continue;
    bits += indice.toString(2).padStart(5, '0');
  }
  const bytes = [];
  for (let i = 0; i + 8 <= bits.length; i += 8) {
    bytes.push(parseInt(bits.slice(i, i + 8), 2));
  }
  return Buffer.from(bytes);
}

function codigoTotp(secretoBase32, momento = Date.now()) {
  const contador = Math.floor(momento / 1000 / 30);
  const buffer = Buffer.alloc(8);
  buffer.writeBigUInt64BE(BigInt(contador));
  const hmac = createHmac('sha1', base32ABytes(secretoBase32)).update(buffer).digest();
  const desplazamiento = hmac[hmac.length - 1] & 0x0f;
  const valor =
    ((hmac[desplazamiento] & 0x7f) << 24) |
    ((hmac[desplazamiento + 1] & 0xff) << 16) |
    ((hmac[desplazamiento + 2] & 0xff) << 8) |
    (hmac[desplazamiento + 3] & 0xff);
  return String(valor % 1_000_000).padStart(6, '0');
}

// --------------------------------------------------------------------------- REST

async function identityToolkit(ruta, cuerpo) {
  const respuesta = await fetch(
    `https://identitytoolkit.googleapis.com/v2/accounts/${ruta}?key=${CLAVE_WEB}`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(cuerpo),
    },
  );
  const datos = await respuesta.json();
  if (!respuesta.ok) {
    throw new Error(`${ruta} → HTTP ${respuesta.status}: ${JSON.stringify(datos.error ?? datos)}`);
  }
  return datos;
}

async function acceder() {
  const respuesta = await fetch(
    `https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${CLAVE_WEB}`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: correo, password: contrasena, returnSecureToken: true }),
    },
  );
  const datos = await respuesta.json();
  return { ok: respuesta.ok, datos };
}

async function factoresDelServidor() {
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
  const datos = await respuesta.json();
  return datos.users?.[0]?.mfaInfo ?? [];
}

const esperar = (ms) => new Promise((r) => setTimeout(r, ms));

// --------------------------------------------------------------------------- Prueba

let uid = null;

try {
  console.log(`Proyecto: ${credenciales.project_id}`);
  console.log(`Cuenta de prueba: ${correo}\n`);

  const usuario = await auth.createUser({ email: correo, password: contrasena, emailVerified: true });
  uid = usuario.uid;
  console.log(`1. Cuenta creada (uid ${uid}), correo marcado como verificado.`);

  const acceso = await acceder();
  if (!acceso.ok) throw new Error(`No se pudo acceder: ${JSON.stringify(acceso.datos.error)}`);
  const idToken = acceso.datos.idToken;
  console.log('2. Acceso con contrasena correcto.');

  const inicio = await identityToolkit('mfaEnrollment:start', {
    idToken,
    totpEnrollmentInfo: {},
  });
  const secreto = inicio.totpSessionInfo.sharedSecretKey;
  const sesion = inicio.totpSessionInfo.sessionInfo;
  console.log(`3. Secreto TOTP generado (${secreto.length} caracteres).`);

  const codigo = codigoTotp(secreto);
  await identityToolkit('mfaEnrollment:finalize', {
    idToken,
    displayName: 'Prueba automatica',
    totpVerificationInfo: { sessionInfo: sesion, verificationCode: codigo },
  });
  console.log(`4. Inscripcion finalizada con el codigo ${codigo}.`);

  const inmediato = await factoresDelServidor();
  console.log(`5. Factores justo despues:  ${inmediato.length}  ${JSON.stringify(inmediato.map((f) => f.mfaEnrollmentId))}`);

  await esperar(15000);
  const a15 = await factoresDelServidor();
  console.log(`6. Factores a los 15 s:     ${a15.length}`);

  await esperar(45000);
  const a60 = await factoresDelServidor();
  console.log(`7. Factores a los 60 s:     ${a60.length}`);

  // La pregunta clave: si la aplicacion vuelve a mostrar la pantalla de inscripcion (por
  // ejemplo porque el backend sigue exigiendo MFA en una sesion que no lo uso), pide un
  // secreto nuevo. Se comprueba si eso destruye el factor que ya estaba inscrito.
  console.log('\n7b. Se pide un secreto NUEVO, como haria la pantalla de inscripcion al volver a abrirse...');
  try {
    await identityToolkit('mfaEnrollment:start', { idToken, totpEnrollmentInfo: {} });
    console.log('7c. El servidor acepto un segundo secreto.');
  } catch (e) {
    console.log(`7c. Rechazado: ${e.message.slice(0, 120)}`);
  }
  const trasSegundoStart = await factoresDelServidor();
  console.log(`7d. Factores tras ese intento: ${trasSegundoStart.length}`);

  // Cuando hace falta segundo factor, Identity Toolkit responde 200 con
  // `mfaPendingCredential` y SIN `idToken`. Mirar solo el codigo HTTP no distingue
  // "entro directamente" de "hay que verificar el segundo factor".
  const segundoAcceso = await acceder();
  const cuerpo = segundoAcceso.datos;
  const pendiente = cuerpo.mfaPendingCredential;
  const info = cuerpo.mfaInfo ?? [];

  if (!segundoAcceso.ok) {
    console.log(`8. El acceso fallo: ${JSON.stringify(cuerpo.error)}`);
  } else if (!pendiente) {
    console.log('8. PROBLEMA: el acceso devolvio sesion sin pedir el segundo factor.');
    console.log('   Con un factor inscrito, el servidor deberia exigirlo siempre.');
  } else {
    console.log(`8. El acceso pidio segundo factor. mfaInfo del reto: ${JSON.stringify(info)}`);

    const enrollmentId = info[0]?.mfaEnrollmentId;
    const factoresAhora = await factoresDelServidor();
    console.log(`   factores en el servidor en este momento: ${factoresAhora.length} ${JSON.stringify(factoresAhora.map((f) => f.mfaEnrollmentId))}`);

    // Aqui es donde desaparece en la maquina del usuario: unos 20 s despues de inscribir,
    // con el reto ya emitido y el codigo aun sin enviar. Se mide en la misma ventana.
    console.log('   esperando a la siguiente ventana de 30 s...');
    for (const segundos of [10, 20, 31]) {
      await esperar(segundos === 10 ? 10000 : 10000 + (segundos === 31 ? 1000 : 0));
      const ahora = await factoresDelServidor();
      console.log(`   a los ${segundos} s del reto: ${ahora.length} factor(es)`);
    }

    const resultado = await identityToolkit('mfaSignIn:finalize', {
      mfaPendingCredential: pendiente,
      mfaEnrollmentId: enrollmentId,
      totpVerificationInfo: { verificationCode: codigoTotp(secreto) },
    });
    console.log(`9. Acceso con segundo factor COMPLETADO (idToken de ${resultado.idToken.length} caracteres).`);

    // La comprobacion que faltaba. En la maquina del usuario el factor desaparece entre 17
    // y 45 s DESPUES de un acceso correcto, no antes. Si aqui tambien se borra, el borrado
    // es del servidor y no de la aplicacion.
    // Se llama a NUESTRO backend con el token recien emitido, que es lo unico que la
    // aplicacion hace y esta prueba no hacia. El backend rechazara la cuenta por dominio,
    // pero antes ejecuta verifyIdToken, que es su unica interaccion con Firebase.
    console.log('\n10. Se llama al backend con ese token (como hace la aplicacion)...');
    try {
      const r = await fetch('http://localhost:8080/api/v1/historial/perfil', {
        headers: { Authorization: `Bearer ${resultado.idToken}` },
      });
      console.log(`    backend respondio ${r.status}: ${(await r.text()).slice(0, 120)}`);
    } catch (e) {
      console.log(`    no se pudo contactar con el backend: ${e.message}`);
    }

    // LA PRUEBA CLAVE. En la aplicacion, la pantalla de inscripcion se vuelve a montar
    // despues de que el usuario ya entro con MFA, y su `mfaEnrollment:start` responde 200
    // en vez del SECOND_FACTOR_LIMIT_EXCEEDED de mas arriba. La unica diferencia es el
    // token: este ya tiene el segundo factor satisfecho.
    console.log('\n10b. Se pide un secreto nuevo CON el token que ya paso por MFA...');
    try {
      const r = await identityToolkit('mfaEnrollment:start', {
        idToken: resultado.idToken,
        totpEnrollmentInfo: {},
      });
      console.log(`     ACEPTADO (200). sessionInfo de ${r.totpSessionInfo.sessionInfo.length} caracteres.`);
    } catch (e) {
      console.log(`     Rechazado: ${e.message.slice(0, 140)}`);
    }
    await esperar(3000);
    const trasStartConMfa = await factoresDelServidor();
    console.log(`10c. Factores 3 s despues: ${trasStartConMfa.length}`);
    if (trasStartConMfa.length === 0) {
      console.log('     >>> ENCONTRADO: pedir un secreto nuevo con una sesion que ya paso');
      console.log('     >>> por MFA BORRA el factor inscrito. Ese es el fallo.');
    }

    console.log('\n11. Se vigila el factor tras el acceso correcto y la llamada al backend:');
    for (const segundos of [3, 15, 30, 45, 60]) {
      await esperar(segundos === 3 ? 3000 : segundos === 15 ? 12000 : 15000);
      const ahora = await factoresDelServidor();
      console.log(`    +${String(segundos).padStart(2)} s: ${ahora.length} factor(es)`);
      if (ahora.length === 0) {
        console.log('    >>> REPRODUCIDO: el factor desaparece. El backend es el causante.');
        break;
      }
    }
  }
} catch (e) {
  console.error('\nFALLO:', e.message);
} finally {
  if (uid) {
    await auth.deleteUser(uid);
    console.log('\nCuenta de prueba eliminada.');
  }
}
