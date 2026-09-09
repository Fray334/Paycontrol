/**
 * Administracion de usuarios de Firebase Authentication.
 *
 *   node usuarios.mjs listar
 *   node usuarios.mjs verificar correo@pe.dpworld.com [otro@pe.dpworld.com ...]
 *   node usuarios.mjs verificar --todos
 *
 * Por que hace falta marcar el correo como verificado:
 *
 *   1. Firebase EXIGE emailVerified=true para que un usuario pueda inscribir un segundo
 *      factor. Sin esto, TOTP no se puede activar y el login con MFA queda bloqueado.
 *   2. El backend rechaza los tokens sin verificar cuando AUTH_REQUIRE_VERIFIED_EMAIL=true.
 *
 * Sobre la decision: emailVerified deberia demostrar control del buzon. Marcarlo por
 * decreto tiene sentido unicamente cuando las cuentas las crea TI para correos corporativos
 * conocidos, porque ahi el control del buzon ya esta acreditado fuera de banda. No lo use
 * para cuentas de autoservicio ni para dominios externos.
 */

import { initializeApp, cert } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { cargarCredenciales } from './credenciales.mjs';

async function todosLosUsuarios(auth) {
  const usuarios = [];
  let pagina = await auth.listUsers(1000);
  usuarios.push(...pagina.users);
  while (pagina.pageToken) {
    pagina = await auth.listUsers(1000, pagina.pageToken);
    usuarios.push(...pagina.users);
  }
  return usuarios;
}

function factoresDe(usuario) {
  const inscritos = usuario.multiFactor?.enrolledFactors ?? [];
  if (inscritos.length === 0) return 'ninguno';
  return inscritos.map((f) => f.factorId ?? 'totp').join(', ');
}

async function listar(auth) {
  const usuarios = await todosLosUsuarios(auth);
  if (usuarios.length === 0) {
    console.log('No hay usuarios en el proyecto.');
    return;
  }

  console.log(`${usuarios.length} usuario(s):\n`);
  console.log(
    'CORREO'.padEnd(36) + 'VERIFICADO'.padEnd(12) + 'SEGUNDO FACTOR'.padEnd(18) + 'ESTADO',
  );
  console.log('-'.repeat(84));

  for (const u of usuarios) {
    console.log(
      (u.email ?? '(sin correo)').padEnd(36) +
        (u.emailVerified ? 'si' : 'NO').padEnd(12) +
        factoresDe(u).padEnd(18) +
        (u.disabled ? 'deshabilitado' : 'activo'),
    );
  }

  const sinVerificar = usuarios.filter((u) => !u.emailVerified);
  const sinFactor = usuarios.filter((u) => (u.multiFactor?.enrolledFactors ?? []).length === 0);

  console.log();
  if (sinVerificar.length > 0) {
    console.log(
      `${sinVerificar.length} sin verificar. No podran inscribir segundo factor hasta corregirlo:`,
    );
    console.log('  node usuarios.mjs verificar --todos');
  }
  if (sinFactor.length > 0) {
    console.log(
      `${sinFactor.length} sin segundo factor. Lo inscriben ellos desde la aplicacion, no se puede hacer por ellos.`,
    );
  }
  if (sinVerificar.length === 0 && sinFactor.length === 0) {
    console.log('Todos verificados y con segundo factor. Puede activar AUTH_REQUIRE_MFA=true.');
  }
}

async function verificar(auth, objetivos) {
  let usuarios;

  if (objetivos.includes('--todos')) {
    usuarios = (await todosLosUsuarios(auth)).filter((u) => !u.emailVerified);
    if (usuarios.length === 0) {
      console.log('Todas las cuentas ya estaban verificadas. No hay nada que hacer.');
      return;
    }
    console.log(`Se marcaran ${usuarios.length} cuenta(s) sin verificar.\n`);
  } else {
    usuarios = [];
    for (const correo of objetivos) {
      try {
        usuarios.push(await auth.getUserByEmail(correo));
      } catch {
        console.error(`  ${correo.padEnd(36)} NO ENCONTRADO`);
      }
    }
  }

  let cambiados = 0;
  for (const u of usuarios) {
    if (u.emailVerified) {
      console.log(`  ${(u.email ?? u.uid).padEnd(36)} ya estaba verificado`);
      continue;
    }
    await auth.updateUser(u.uid, { emailVerified: true });
    console.log(`  ${(u.email ?? u.uid).padEnd(36)} verificado`);
    cambiados++;
  }

  console.log(`\n${cambiados} cuenta(s) actualizadas.`);
  if (cambiados > 0) {
    console.log('Ya pueden inscribir su segundo factor al entrar en la aplicacion.');
  }
}

// ---------------------------------------------------------------------------------------

const comando = process.argv[2];

if (!comando || !['listar', 'verificar'].includes(comando)) {
  console.log(`Uso:
  node usuarios.mjs listar
  node usuarios.mjs verificar <correo> [correo...]
  node usuarios.mjs verificar --todos

Opcional: --credenciales <ruta-al-service-account.json>`);
  process.exit(1);
}

try {
  const credenciales = cargarCredenciales();
  initializeApp({ credential: cert(credenciales), projectId: credenciales.project_id });
  const auth = getAuth();
  console.log(`Proyecto: ${credenciales.project_id}\n`);

  if (comando === 'listar') {
    await listar(auth);
  } else {
    const objetivos = process.argv.slice(3).filter((a) => a !== '--credenciales');
    if (objetivos.length === 0) {
      console.error('Indique al menos un correo, o --todos');
      process.exit(1);
    }
    await verificar(auth, objetivos);
  }
} catch (e) {
  console.error('\nError:', e.message);
  if (String(e.message).includes('PERMISSION_DENIED')) {
    console.error('Asigne el rol "Firebase Authentication Admin" a la cuenta de servicio.');
  }
  process.exit(1);
}
