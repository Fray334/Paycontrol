/**
 * Habilita TOTP como segundo factor en Firebase Authentication with Identity Platform.
 *
 * Es necesario porque la consola de Firebase NO expone TOTP: su pagina de proveedores solo
 * muestra la opcion de SMS. TOTP se configura unicamente por Admin SDK o por la API REST
 * de Identity Toolkit.
 *
 * Uso:
 *   cd tools
 *   npm install
 *   node habilitar-totp.mjs
 *
 * La cuenta de servicio se localiza sola en backend/secrets/. Con varias, use
 * --credenciales <ruta>.
 *
 * Requiere que la cuenta de servicio tenga el rol "Firebase Authentication Admin".
 */

import { initializeApp, cert } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { cargarCredenciales } from './credenciales.mjs';

let credenciales;
try {
  credenciales = cargarCredenciales();
} catch (e) {
  console.error(e.message);
  process.exit(1);
}

initializeApp({ credential: cert(credenciales), projectId: credenciales.project_id });

const auth = getAuth();

try {
  console.log(`Proyecto: ${credenciales.project_id}`);

  const antes = await auth.projectConfigManager().getProjectConfig();
  console.log('Configuracion actual de MFA:',
    JSON.stringify(antes.multiFactorConfig ?? '(sin configurar)', null, 2));

  const config = await auth.projectConfigManager().updateProjectConfig({
    multiFactorConfig: {
      // ENABLED: el usuario puede inscribir un segundo factor.
      // Use 'MANDATORY' para exigirlo a todos; conviene dejarlo en ENABLED hasta que el
      // equipo haya inscrito su factor, o nadie podra entrar.
      state: 'ENABLED',
      factorIds: [],
      providerConfigs: [
        {
          state: 'ENABLED',
          totpProviderConfig: {
            // Ventanas de 30 s aceptadas antes y despues de la actual. Compensa el desfase
            // de reloj del telefono. 5 es el valor por defecto (rango admitido: 0-10).
            adjacentIntervals: 5,
          },
        },
      ],
    },
  });

  console.log('\nTOTP habilitado. Configuracion resultante:');
  console.log(JSON.stringify(config.multiFactorConfig, null, 2));
  console.log('\nCompruebelo en la consola: Authentication -> Sign-in method -> Opciones avanzadas.');
} catch (e) {
  console.error('\nFallo al habilitar TOTP:', e.message);
  if (String(e.message).includes('PERMISSION_DENIED')) {
    console.error('Asigne el rol "Firebase Authentication Admin" a la cuenta de servicio.');
  }
  if (String(e.message).includes('CONFIGURATION_NOT_FOUND')) {
    console.error('El proyecto no tiene Identity Platform habilitado todavia.');
  }
  process.exit(1);
}
