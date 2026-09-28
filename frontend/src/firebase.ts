/**
 * Inicializacion de Firebase y operaciones de autenticacion.
 *
 * Todo lo que hay aqui es publico por naturaleza: identificadores de proyecto y llamadas al
 * servicio de identidad de Google. La aplicacion no toma ninguna decision de autorizacion en
 * el navegador; se limita a obtener un ID token y adjuntarlo a cada peticion. Quien decide
 * que puede hacer cada usuario es el backend.
 */

import { initializeApp } from 'firebase/app';
import {
  browserLocalPersistence,
  confirmPasswordReset,
  getAuth,
  getMultiFactorResolver,
  multiFactor,
  onAuthStateChanged,
  setPersistence,
  signInWithEmailAndPassword,
  signOut,
  TotpMultiFactorGenerator,
  verifyPasswordResetCode,
  type MultiFactorError,
  type MultiFactorResolver,
  type TotpSecret,
  type User,
} from 'firebase/auth';

const configuracion = {
  apiKey: import.meta.env.VITE_FIREBASE_API_KEY,
  authDomain: import.meta.env.VITE_FIREBASE_AUTH_DOMAIN,
  projectId: import.meta.env.VITE_FIREBASE_PROJECT_ID,
  appId: import.meta.env.VITE_FIREBASE_APP_ID,
};

for (const [clave, valor] of Object.entries(configuracion)) {
  if (!valor) {
    // Sin esto el fallo aparece mas tarde como un error opaco del SDK.
    throw new Error(
      `Falta la variable VITE_FIREBASE_${clave.toUpperCase()} en frontend/.env`,
    );
  }
}

const app = initializeApp(configuracion);
export const auth = getAuth(app);

// La sesion sobrevive al cierre del navegador. El backend sigue exigiendo un token vigente
// y comprueba en cada peticion que no haya sido revocado.
void setPersistence(auth, browserLocalPersistence);

export const NOMBRE_APLICACION = 'PayControl';

/** Resultado de un intento de acceso. */
export type ResultadoAcceso =
  | { estado: 'autenticado' }
  | { estado: 'requiere_segundo_factor'; resolver: MultiFactorResolver }
  | { estado: 'requiere_inscripcion' };

export async function acceder(correo: string, contrasena: string): Promise<ResultadoAcceso> {
  try {
    const credencial = await signInWithEmailAndPassword(auth, correo, contrasena);
    // Sin segundo factor inscrito, Firebase deja pasar directamente. Se detecta aqui para
    // llevar al usuario a inscribirlo antes de dejarle usar la aplicacion.
    const inscritos = multiFactor(credencial.user).enrolledFactors;
    return inscritos.length === 0
      ? { estado: 'requiere_inscripcion' }
      : { estado: 'autenticado' };
  } catch (error) {
    const fallo = error as MultiFactorError;
    if (fallo.code === 'auth/multi-factor-auth-required') {
      return { estado: 'requiere_segundo_factor', resolver: getMultiFactorResolver(auth, fallo) };
    }
    throw error;
  }
}

/** Completa el acceso aportando el codigo de la aplicacion de autenticacion. */
export async function resolverSegundoFactor(
  resolver: MultiFactorResolver,
  codigo: string,
): Promise<void> {
  // Se toma el factor TOTP inscrito mas recientemente, no `hints[0]`.
  //
  // Cada inscripcion anade un factor nuevo en vez de reemplazar al anterior, asi que una
  // cuenta que paso por varios intentos acumula varios. Cada uno tiene su propio secreto y
  // solo valida los codigos de SU entrada en la aplicacion del telefono. Si se afirma
  // contra el mas antiguo mientras el usuario lee el codigo de la entrada que acaba de
  // escanear, el servidor responde 400 aunque el codigo sea correcto.
  if (resolver.hints.length === 0) {
    throw new Error('La cuenta no tiene ningun segundo factor utilizable');
  }
  const totp = resolver.hints.filter((h) => h.factorId === TotpMultiFactorGenerator.FACTOR_ID);
  const candidatos = totp.length > 0 ? totp : resolver.hints;
  const pista = candidatos.reduce((masReciente, actual) =>
    Date.parse(actual.enrollmentTime ?? '') > Date.parse(masReciente.enrollmentTime ?? '')
      ? actual
      : masReciente,
  );
  const asercion = TotpMultiFactorGenerator.assertionForSignIn(pista.uid, codigo.trim());
  await resolver.resolveSignIn(asercion);
}

/**
 * Genera el secreto TOTP y la URL del codigo QR.
 *
 * El secreto se crea en el dispositivo del usuario: por eso la inscripcion no se puede
 * hacer desde el panel de administracion en su nombre.
 */
export async function generarSecretoTotp(
  usuario: User,
): Promise<{ secreto: TotpSecret; urlQr: string; claveManual: string }> {
  const sesion = await multiFactor(usuario).getSession();
  const secreto = await TotpMultiFactorGenerator.generateSecret(sesion);
  const urlQr = secreto.generateQrCodeUrl(usuario.email ?? 'usuario', NOMBRE_APLICACION);
  return { secreto, urlQr, claveManual: secreto.secretKey };
}

/** Confirma la inscripcion con el primer codigo que muestra la aplicacion del usuario. */
export async function inscribirTotp(
  usuario: User,
  secreto: TotpSecret,
  codigo: string,
  nombreDispositivo = 'Aplicacion de autenticacion',
): Promise<void> {
  const asercion = TotpMultiFactorGenerator.assertionForEnrollment(secreto, codigo.trim());
  await multiFactor(usuario).enroll(asercion, nombreDispositivo);
}

/**
 * Correo al que pertenece el codigo del enlace «defina su contraseña» (F6). Falla si el codigo
 * ya se uso o caduco, antes de que la persona escriba nada.
 */
export function correoDelEnlace(codigo: string): Promise<string> {
  return verifyPasswordResetCode(auth, codigo);
}

/** Fija la contraseña con el codigo del enlace. El codigo sirve una sola vez. */
export function definirContrasena(codigo: string, contrasena: string): Promise<void> {
  return confirmPasswordReset(auth, codigo, contrasena);
}

export function cerrarSesion(): Promise<void> {
  return signOut(auth);
}

export function observarSesion(alCambiar: (usuario: User | null) => void): () => void {
  return onAuthStateChanged(auth, alCambiar);
}

/**
 * Traduce los codigos de error de Firebase a mensajes utiles.
 *
 * Deliberadamente no se distingue entre "usuario inexistente" y "contrasena incorrecta":
 * hacerlo permitiria averiguar que correos estan dados de alta.
 */
/**
 * Respuesta cruda del servidor de identidad, cuando el SDK la conserva.
 *
 * Los errores propios de TOTP (`INVALID_TOTP_VERIFICATION_CODE`, `MFA_ENROLLMENT_NOT_FOUND`)
 * no tienen un codigo `auth/...` equivalente, asi que el SDK los entrega como
 * `auth/internal-error` con el cuerpo original aqui dentro. Sin mirarlo, un codigo mal
 * tecleado y una cuenta mal configurada producen el mismo mensaje inutil.
 */
function respuestaDelServidor(error: unknown): string {
  const datos = (error as { customData?: { serverResponse?: unknown } })?.customData;
  const respuesta = datos?.serverResponse;
  if (!respuesta) return '';
  const texto = typeof respuesta === 'string' ? respuesta : JSON.stringify(respuesta);
  return texto.toUpperCase();
}

/** Codigo tecnico del fallo, para mostrarlo en desarrollo y en los informes de incidencia. */
export function detalleTecnico(error: unknown): string {
  const codigo = (error as { code?: string })?.code ?? '';
  const servidor = respuestaDelServidor(error);
  const marca = /"MESSAGE"\s*:\s*"([A-Z_0-9 :]+)"/.exec(servidor)?.[1];
  return [codigo, marca].filter(Boolean).join(' · ');
}

export function mensajeDeError(error: unknown): string {
  const codigo = (error as { code?: string })?.code ?? '';
  const servidor = respuestaDelServidor(error);

  // Se mira primero la respuesta del servidor: cuando el SDK no sabe traducir un error de
  // TOTP lo envuelve en `auth/internal-error`, que por si solo no dice nada.
  if (servidor.includes('INVALID_TOTP_VERIFICATION_CODE') || servidor.includes('INVALID_CODE')) {
    return 'El código no es válido. Espere a que cambie en su aplicación e introduzca el nuevo, y compruebe que la hora del teléfono sea automática.';
  }
  if (servidor.includes('MFA_ENROLLMENT_NOT_FOUND')) {
    return 'El segundo factor de esta cuenta ya no existe. Borre la entrada «PayControl» de su aplicación de autenticación y vuelva a configurarlo.';
  }
  if (servidor.includes('SECOND_FACTOR_EXISTS') || servidor.includes('SECOND_FACTOR_LIMIT')) {
    return 'Esta cuenta ya tiene un segundo factor configurado. Cierre sesión y entre de nuevo.';
  }
  if (servidor.includes('UNVERIFIED_EMAIL')) {
    return 'Su correo no está verificado. Contacte al administrador.';
  }
  if (servidor.includes('TOTP_NOT_ENABLED') || servidor.includes('OPERATION_NOT_ALLOWED')) {
    return 'La autenticación en dos pasos no está habilitada en el proyecto. Contacte al administrador.';
  }

  switch (codigo) {
    case 'auth/invalid-credential':
    case 'auth/wrong-password':
    case 'auth/user-not-found':
      return 'Correo o contraseña incorrectos.';
    case 'auth/invalid-email':
      return 'El correo no tiene un formato válido.';
    case 'auth/user-disabled':
      return 'Esta cuenta está deshabilitada. Contacte al administrador.';
    case 'auth/too-many-requests':
      return 'Demasiados intentos fallidos. Espere unos minutos antes de volver a intentarlo.';
    case 'auth/invalid-verification-code':
    case 'auth/code-expired':
    case 'auth/totp-challenge-timeout':
      return 'El código no es válido o ya caducó. Espere a que cambie en su aplicación e introduzca el nuevo.';
    case 'auth/multi-factor-info-not-found':
    case 'auth/invalid-mfa-enrollment-id':
      return 'El segundo factor de esta cuenta ya no existe. Borre la entrada «PayControl» de su aplicación de autenticación y vuelva a configurarlo.';
    case 'auth/invalid-multi-factor-session':
      return 'La sesión de verificación caducó. Vuelva a iniciar sesión.';
    case 'auth/second-factor-already-in-use':
    case 'auth/maximum-second-factor-count-exceeded':
      return 'Esta cuenta ya tiene un segundo factor configurado. Cierre sesión y entre de nuevo.';
    case 'auth/unverified-email':
      return 'Su correo no está verificado. Contacte al administrador.';
    case 'auth/expired-action-code':
    case 'auth/invalid-action-code':
      return 'El enlace ya se usó o caducó. Pida uno nuevo en la pantalla de acceso.';
    case 'auth/weak-password':
    case 'auth/password-does-not-meet-requirements':
      return 'La contraseña no cumple los requisitos. Use al menos 10 caracteres, con letras y números.';
    case 'auth/network-request-failed':
      return 'No hay conexión con el servicio de autenticación.';
    default:
      return 'No se pudo completar la operación. Intente nuevamente.';
  }
}
