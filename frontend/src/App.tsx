import { PantallaAcceso } from './auth/PantallaAcceso';
import { InscribirSegundoFactor } from './auth/InscribirSegundoFactor';
import { useSesion } from './auth/SesionContexto';
import { Principal } from './paginas/Principal';

/**
 * Enrutado por estado de sesion.
 *
 * El orden de las comprobaciones importa: sin usuario se pide acceso; con usuario pero sin
 * segundo factor se obliga a inscribirlo antes de nada; y solo si el backend acepto el token
 * se entra a la aplicacion. Un token valido para Firebase puede seguir siendo rechazado por
 * el backend, por ejemplo si el dominio del correo no esta autorizado.
 */
export function App() {
  const { cargando, usuario, perfil, requiereInscripcion, rechazadoPorBackend, salir } = useSesion();

  if (cargando) {
    return (
      <div className="pantalla-centrada">
        <div className="cargando">Cargando…</div>
      </div>
    );
  }

  if (!usuario) {
    return <PantallaAcceso />;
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
