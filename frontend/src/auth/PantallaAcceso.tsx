import { useState } from 'react';
import type { MultiFactorResolver } from 'firebase/auth';
import { acceder, detalleTecnico, mensajeDeError, resolverSegundoFactor } from '../firebase';
import { AvisoError } from '../componentes/AvisoError';
import { ContadorCodigo } from '../componentes/ContadorCodigo';
import { codigoYaUsado, registrarCodigo } from './codigosUsados';

/**
 * Acceso en dos etapas: credenciales y, si la cuenta ya tiene segundo factor inscrito,
 * el codigo de la aplicacion de autenticacion.
 *
 * El caso de cuenta sin segundo factor no se resuelve aqui: Firebase completa el acceso y
 * es el enrutador quien deriva a la pantalla de inscripcion.
 */
export function PantallaAcceso() {
  const [correo, setCorreo] = useState('');
  const [contrasena, setContrasena] = useState('');
  const [codigo, setCodigo] = useState('');
  const [resolver, setResolver] = useState<MultiFactorResolver | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [detalle, setDetalle] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  function registrarFallo(e: unknown) {
    setError(mensajeDeError(e));
    setDetalle(detalleTecnico(e));
    console.error('[acceso]', detalleTecnico(e), e);
  }

  async function enviarCredenciales(evento: React.FormEvent) {
    evento.preventDefault();
    setError(null);
    setDetalle(null);
    setEnviando(true);
    try {
      const resultado = await acceder(correo.trim(), contrasena);
      if (resultado.estado === 'requiere_segundo_factor') {
        setResolver(resultado.resolver);
      }
      // En los otros dos casos el observador de sesion se encarga de la navegacion.
    } catch (e) {
      registrarFallo(e);
    } finally {
      setEnviando(false);
    }
  }

  async function enviarCodigo(evento: React.FormEvent) {
    evento.preventDefault();
    if (!resolver) return;
    setError(null);
    setDetalle(null);
    setEnviando(true);
    try {
      // Se anota antes de enviarlo: si el servidor lo acepta queda gastado igualmente, y
      // asi nunca se ofrece de nuevo como valido.
      registrarCodigo(codigo);
      await resolverSegundoFactor(resolver, codigo);
    } catch (e) {
      registrarFallo(e);
      const codigoFirebase = (e as { code?: string })?.code ?? '';

      // Estos dos errores dicen que el factor al que apunta el `resolver` ya no existe en
      // el servidor. Insistir con otro codigo no puede funcionar: el servidor rechaza el
      // identificador antes de mirar los digitos. Se descarta el `resolver` y se vuelve a
      // las credenciales, que es lo unico que reconstruye el estado.
      if (
        codigoFirebase === 'auth/invalid-mfa-enrollment-id' ||
        codigoFirebase === 'auth/multi-factor-info-not-found'
      ) {
        setResolver(null);
        setCodigo('');
        setContrasena('');
        return;
      }

      setCodigo('');
    } finally {
      setEnviando(false);
    }
  }

  // Cubre tambien el codigo usado al inscribir el factor, porque la memoria vive en la
  // pestana y no en esta pantalla: entre inscribir y entrar pasan segundos, y la
  // aplicacion del telefono sigue mostrando el mismo numero.
  const yaRechazado = codigo.length === 6 && codigoYaUsado(codigo);

  return (
    <div className="pantalla-centrada">
      <div className="tarjeta tarjeta-acceso">
        <header className="cabecera-marca">
          <h1>PayControl</h1>
          <p>Solicitudes de anticipo · DP World Logistics</p>
        </header>

        {error && <AvisoError mensaje={error} detalle={detalle} />}

        {!resolver ? (
          <form onSubmit={enviarCredenciales} className="formulario">
            <label htmlFor="correo">Correo corporativo</label>
            <input
              id="correo"
              type="email"
              autoComplete="username"
              required
              value={correo}
              onChange={(e) => setCorreo(e.target.value)}
              placeholder="nombre@pe.dpworld.com"
              disabled={enviando}
            />

            <label htmlFor="contrasena">Contraseña</label>
            <input
              id="contrasena"
              type="password"
              autoComplete="current-password"
              required
              value={contrasena}
              onChange={(e) => setContrasena(e.target.value)}
              disabled={enviando}
            />

            <button type="submit" className="boton boton-primario" disabled={enviando}>
              {enviando ? 'Verificando…' : 'Ingresar'}
            </button>
          </form>
        ) : (
          <form onSubmit={enviarCodigo} className="formulario">
            <p className="texto-ayuda">
              Introduzca el código de 6 dígitos que muestra su aplicación de autenticación.
              Si acaba de fallar, <strong>espere a que el código cambie</strong>: cada uno
              sirve una sola vez.
            </p>

            <label htmlFor="codigo">Código de verificación</label>
            <input
              id="codigo"
              inputMode="numeric"
              autoComplete="one-time-code"
              pattern="[0-9]{6}"
              maxLength={6}
              required
              autoFocus
              value={codigo}
              onChange={(e) => setCodigo(e.target.value.replace(/\D/g, ''))}
              className="entrada-codigo"
              disabled={enviando}
            />

            <ContadorCodigo avisoDeReuso={yaRechazado} />

            <button
              type="submit"
              className="boton boton-primario"
              disabled={enviando || codigo.length !== 6 || yaRechazado}
            >
              {enviando ? 'Verificando…' : 'Confirmar'}
            </button>

            <button
              type="button"
              className="boton boton-texto"
              onClick={() => {
                setResolver(null);
                setCodigo('');
                setError(null);
                setDetalle(null);
              }}
            >
              Volver
            </button>
          </form>
        )}

        <footer className="pie-tarjeta">
          Acceso restringido al personal autorizado de DP World Logistics.
        </footer>
      </div>
    </div>
  );
}
