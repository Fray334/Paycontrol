import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import type { User } from 'firebase/auth';
import { cerrarSesion, observarSesion } from '../firebase';
import { api, ErrorApi } from '../api/cliente';
import { ErrorTurnstile } from '../api/turnstile';
import type { Perfil } from '../api/tipos';

/**
 * Estado de la sesion.
 *
 * El perfil (nombre, roles) lo dicta el BACKEND, no el token de Firebase. Firebase acredita
 * quien eres; que puedes hacer lo decide el servidor. Si el rol viniese de un claim del
 * cliente, bastaria manipularlo para entrar al panel de administracion.
 */
interface Sesion {
  cargando: boolean;
  usuario: User | null;
  perfil: Perfil | null;
  /** Ha iniciado sesion pero aun no ha inscrito su segundo factor. */
  requiereInscripcion: boolean;
  /** El backend rechazo el token: dominio no permitido, sin MFA o correo sin verificar. */
  rechazadoPorBackend: string | null;
  refrescarPerfil: () => Promise<void>;
  salir: () => Promise<void>;
}

const Contexto = createContext<Sesion | null>(null);

export function ProveedorSesion({ children }: { children: ReactNode }) {
  const [cargando, setCargando] = useState(true);
  const [usuario, setUsuario] = useState<User | null>(null);
  const [perfil, setPerfil] = useState<Perfil | null>(null);
  const [requiereInscripcion, setRequiereInscripcion] = useState(false);
  const [rechazadoPorBackend, setRechazadoPorBackend] = useState<string | null>(null);

  const cargarPerfil = useCallback(async (u: User | null) => {
    if (!u) {
      setPerfil(null);
      setRequiereInscripcion(false);
      setRechazadoPorBackend(null);
      return;
    }

    // Se pregunta al servidor y se obedece su respuesta. La version anterior decidia aqui,
    // leyendo enrolledFactors y los claims del token, y fallaba: esos datos salen de la
    // copia local de Firebase, que se queda obsoleta y provocaba pedir el QR a quien ya lo
    // habia inscrito. El backend es el unico que sabe si un token cumple la politica.
    try {
      setPerfil(await api.get<Perfil>('/api/v1/historial/perfil'));
      setRequiereInscripcion(false);
      setRechazadoPorBackend(null);
      return;
    } catch (e) {
      setPerfil(null);

      if (e instanceof ErrorTurnstile) {
        // La verificacion antibot de la sesion no se completo (docs/specs/captcha-acceso.md).
        setRechazadoPorBackend(`${e.message} Recargue la página para intentarlo de nuevo.`);
        return;
      }
      if (!(e instanceof ErrorApi)) {
        setRechazadoPorBackend('No se pudo contactar con el servidor.');
        return;
      }

      if (!e.esSesionInvalida) {
        setRechazadoPorBackend(e.message);
        return;
      }

      switch (e.motivo) {
        case 'mfa_requerido':
          // Falta inscribir el segundo factor, o la sesion se abrio sin usarlo.
          setRequiereInscripcion(true);
          setRechazadoPorBackend(null);
          return;

        case 'token_revocado':
          // Firebase revoca los tokens al inscribir un segundo factor o al cambiar la
          // contrasena. No hay nada que corregir: basta con volver a entrar.
          await cerrarSesion();
          return;

        default: {
          // Puede ser la cuenta, o que el proveedor de identidad no arrancara en el
          // servidor. Culpar al usuario cuando el fallo es del servidor manda a buscar el
          // problema al sitio equivocado.
          try {
            const estado = await api.get<{ autenticacionOperativa: boolean; mensaje?: string }>(
              '/api/v1/publico/estado',
            );
            setRechazadoPorBackend(
              estado.autenticacionOperativa
                ? e.message
                : (estado.mensaje ?? 'El servicio de autenticación no está disponible.'),
            );
          } catch {
            setRechazadoPorBackend('No se pudo verificar su acceso.');
          }
        }
      }
    }
  }, []);

  useEffect(() => {
    return observarSesion(async (u) => {
      setUsuario(u);
      await cargarPerfil(u);
      setCargando(false);
    });
  }, [cargarPerfil]);

  const valor = useMemo<Sesion>(
    () => ({
      cargando,
      usuario,
      perfil,
      requiereInscripcion,
      rechazadoPorBackend,
      refrescarPerfil: async () => {
        // Tras inscribir el segundo factor hay que renovar el token: el claim que lo
        // acredita solo aparece en tokens emitidos despues de la inscripcion.
        if (usuario) {
          await usuario.getIdToken(true);
          await usuario.reload();
        }
        await cargarPerfil(usuario);
      },
      salir: async () => {
        await cerrarSesion();
        setPerfil(null);
        setRequiereInscripcion(false);
        setRechazadoPorBackend(null);
      },
    }),
    [cargando, usuario, perfil, requiereInscripcion, rechazadoPorBackend, cargarPerfil],
  );

  return <Contexto.Provider value={valor}>{children}</Contexto.Provider>;
}

export function useSesion(): Sesion {
  const contexto = useContext(Contexto);
  if (!contexto) {
    throw new Error('useSesion debe usarse dentro de ProveedorSesion');
  }
  return contexto;
}
