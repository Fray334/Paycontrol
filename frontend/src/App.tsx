import { useState } from 'react';
import { PantallaAcceso } from './auth/PantallaAcceso';
import { DefinirContrasena, type SalidaDelEnlace } from './auth/DefinirContrasena';
import { InscribirSegundoFactor } from './auth/InscribirSegundoFactor';
import { useSesion } from './auth/SesionContexto';
import { Principal } from './paginas/Principal';

/** Codigo del enlace «cree su contraseña», si se entro por el. */
function codigoDelEnlace(): string | null {
  if (window.location.pathname !== '/definir-contrasena') return null;
  return new URLSearchParams(window.location.search).get('oobCode');
}

/**
 * Enrutado por estado de sesion.
 *
 * El orden de las comprobaciones importa: el enlace para definir la contraseña va primero, porque
 * dentro abre y cierra sesion y no debe desmontarse a mitad; sin usuario se pide acceso; con
 * usuario pero sin segundo factor se obliga a inscribirlo antes de nada; y solo si el backend
 * acepto el token se entra a la aplicacion. Un token valido para Firebase puede seguir siendo
 * rechazado por el backend, por ejemplo si el correo no esta en la lista de acceso.
 */
export function App() {
  const { cargando, usuario, perfil, requiereInscripcion, rechazadoPorBackend, salir } = useSesion();
  const [enlace, setEnlace] = useState<string | null>(codigoDelEnlace);
  const [salida, setSalida] = useState<SalidaDelEnlace | undefined>();

  if (enlace) {
    return (
      <DefinirContrasena
        codigo={enlace}
        alSalir={(s) => {
          // El codigo ya no sirve: se quita de la barra para que una recarga no vuelva aqui.
          window.history.replaceState(null, '', '/');
          setSalida(s);
          setEnlace(null);
        }}
      />
    );
  }

  if (cargando) {
    return (
      <div className="pantalla-centrada">
        <div className="cargando">Cargando…</div>
      </div>
    );
  }

  if (!usuario) {
    return <PantallaAcceso correoInicial={salida?.correo} avisoInicial={salida?.aviso} />;
  }

  if (requiereInscripcion) {
    return <InscribirSegundoFactor />;
  }

  if (rechazadoPorBackend) {
    return (
      <div className="pantalla-centrada">
        <div className="tarjeta tarjeta-acceso">
          <header className="cabecera-marca">
            <h1>Acceso no autorizado</h1>
          </header>
          <div className="aviso aviso-error" role="alert">
            {rechazadoPorBackend}
          </div>
          <p className="texto-ayuda">Sesión iniciada como {usuario.email}</p>
          <button type="button" className="boton boton-primario" onClick={() => void salir()}>
            Cerrar sesión
          </button>
        </div>
      </div>
    );
  }

  if (!perfil) {
    return (
      <div className="pantalla-centrada">
        <div className="cargando">Verificando permisos…</div>
      </div>
    );
  }

  return <Principal />;
}
