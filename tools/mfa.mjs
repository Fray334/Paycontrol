/**
 * Diagnostico y limpieza del segundo factor.
 *
 *   node mfa.mjs estado [correo]         Muestra los factores inscritos de una cuenta
 *   node mfa.mjs limpiar <correo>        Borra los factores inscritos de esa cuenta
 *
 * Para que sirve `limpiar`: una inscripcion a medias deja la aplicacion de autenticacion
 * del telefono con una entrada que Firebase no reconoce, y el usuario se queda dando
 * vueltas entre "inscriba su segundo factor" y "codigo invalido". Borrar el factor desde
 * aqui devuelve la cuenta al punto de partida para que lo inscriba limpio.
 *
 * No imprime hashes de contrasena ni ningun otro secreto de la cuenta.
 */

import { initializeApp, cert } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { cargarCredenciales } from './credenciales.mjs';

function fecha(valor) {
  return valor ? new Date(valor).toISOString().replace('T', ' ').slice(0, 19) : '—';
}

function mostrar(usuario) {
  const factores = usuario.multiFactor?.enrolledFactors ?? [];

  console.log(`Cuenta:            ${usuario.email ?? '(sin correo)'}`);
  console.log(`  uid:             ${usuario.uid}`);
  console.log(`  verificado:      ${usuario.emailVerified ? 'si' : 'NO'}`);
  console.log(`  creada:          ${fecha(usuario.metadata?.creationTime)}`);
  console.log(`  ultimo acceso:   ${fecha(usuario.metadata?.lastSignInTime)}`);
  // Firebase adelanta esta marca al inscribir un segundo factor o al cambiar la
  // contrasena: todo token emitido antes queda revocado. Si es reciente, hubo una
  // inscripcion (o un intento) hace poco.
  console.log(`  tokens validos desde: ${fecha(usuario.tokensValidAfterTime)}`);

  if (factores.length === 0) {
    console.log('  segundo factor:  NINGUNO INSCRITO');
    console.log('    → al entrar, la aplicacion debe llevarle a la pantalla de inscripcion.');
    console.log('    → si en su lugar le pide un codigo de 6 digitos, borre la entrada');
    console.log('      "PayControl" de su aplicacion de autenticacion: es un resto de un');
    console.log('      intento anterior y ningun codigo suyo sera valido.');
    return;
  }

  console.log(`  segundo factor:  ${factores.length} inscrito(s)`);
  for (const f of factores) {
    console.log(`    - ${f.factorId ?? 'totp'}  uid=${f.uid}`);
    console.log(`      nombre:      ${f.displayName ?? '(sin nombre)'}`);
    console.log(`      inscrito el: ${fecha(f.enrollmentTime)}`);
  }
  if (factores.length > 1) {
    console.log('    AVISO: hay mas de un factor. La pantalla de acceso usa el primero, y');
    console.log('    los codigos de los demas seran rechazados. Conviene dejar solo uno:');
    console.log(`      node mfa.mjs limpiar ${usuario.email}`);
  }
}

async function estado(auth, correo) {
  if (correo) {
    mostrar(await auth.getUserByEmail(correo));
    return;
  }
  const pagina = await auth.listUsers(1000);
  for (const u of pagina.users) {
    mostrar(u);
    console.log();
  }
}

async function limpiar(auth, correo) {
  const usuario = await auth.getUserByEmail(correo);
  const factores = usuario.multiFactor?.enrolledFactors ?? [];
  if (factores.length === 0) {
    console.log(`${correo} ya no tiene ningun factor inscrito. No hay nada que borrar.`);
    return;
  }
  // null borra todos los factores; undefined los dejaria intactos.
  await auth.updateUser(usuario.uid, { multiFactor: { enrolledFactors: null } });
  console.log(`${correo}: ${factores.length} factor(es) borrado(s).`);
  console.log('Borre tambien la entrada "PayControl" de la aplicacion de autenticacion del');
  console.log('telefono antes de volver a inscribir, o quedaran dos entradas identicas.');
}

// ---------------------------------------------------------------------------------------

const comando = process.argv[2];
const argumento = process.argv[3];

if (!comando || !['estado', 'limpiar'].includes(comando)) {
  console.log(`Uso:
  node mfa.mjs estado [correo]
  node mfa.mjs limpiar <correo>`);
  process.exit(1);
}

try {
  const credenciales = cargarCredenciales();
  initializeApp({ credential: cert(credenciales), projectId: credenciales.project_id });
  const auth = getAuth();
  console.log(`Proyecto: ${credenciales.project_id}\n`);

  if (comando === 'estado') {
    await estado(auth, argumento);
  } else {
    if (!argumento) {
      console.error('Indique el correo de la cuenta.');
      process.exit(1);
    }
    await limpiar(auth, argumento);
  }
} catch (e) {
  console.error('\nError:', e.message);
  process.exit(1);
}
