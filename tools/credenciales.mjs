/**
 * Localiza y carga la cuenta de servicio de Firebase.
 *
 * Google descarga el JSON con un nombre generado (paycontrol-...-firebase-adminsdk-....json),
 * asi que fijar un nombre concreto obliga a renombrar el archivo o a romper los scripts. Se
 * busca el unico .json del directorio de secretos y, si hay mas de uno, se exige elegir.
 */

import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { join } from 'node:path';

const DIRECTORIO_POR_DEFECTO = '../backend/secrets';

export function cargarCredenciales(argv = process.argv) {
  const indice = argv.indexOf('--credenciales');
  if (indice !== -1 && argv[indice + 1]) {
    return leer(argv[indice + 1]);
  }

  // Un argumento suelto que apunte a un archivo existente tambien vale.
  const suelto = argv.slice(2).find((a) => a.endsWith('.json') && existsSync(a));
  if (suelto) {
    return leer(suelto);
  }

  if (!existsSync(DIRECTORIO_POR_DEFECTO)) {
    throw new Error(
      `No existe ${DIRECTORIO_POR_DEFECTO}. Descargue la cuenta de servicio ` +
        '(Configuracion del proyecto -> Cuentas de servicio -> Generar nueva clave privada).',
    );
  }

  const candidatos = readdirSync(DIRECTORIO_POR_DEFECTO).filter((f) => f.endsWith('.json'));
  if (candidatos.length === 0) {
    throw new Error(`No hay ningun .json en ${DIRECTORIO_POR_DEFECTO}`);
  }
  if (candidatos.length > 1) {
    throw new Error(
      `Hay varios .json en ${DIRECTORIO_POR_DEFECTO}. Indique cual con --credenciales <ruta>:\n  ` +
        candidatos.join('\n  '),
    );
  }
  return leer(join(DIRECTORIO_POR_DEFECTO, candidatos[0]));
}

function leer(ruta) {
  let contenido;
  try {
    contenido = readFileSync(ruta, 'utf8');
  } catch (e) {
    throw new Error(`No se pudo leer ${ruta}: ${e.message}`);
  }
  const json = JSON.parse(contenido);
  if (!json.project_id || !json.private_key) {
    throw new Error(`${ruta} no parece una cuenta de servicio de Firebase`);
  }
  return json;
}
