import { useState } from 'react';
import type { MultiFactorResolver } from 'firebase/auth';
import { acceder, detalleTecnico, mensajeDeError, resolverSegundoFactor } from '../firebase';
import { api, ErrorApi } from '../api/cliente';
import { ErrorTurnstile, obtenerTokenTurnstile } from '../api/turnstile';
import { guardarTokenDeAcceso } from '../api/sesionVerificada';
import { AvisoError } from '../componentes/AvisoError';
import { ContadorCodigo } from '../componentes/ContadorCodigo';
import { codigoYaUsado, registrarCodigo } from './codigosUsados';

interface Props {
  /** Correo ya conocido, por ejemplo al volver de definir la contraseña. */
  correoInicial?: string;
  /** Aviso de exito que se muestra encima del formulario. */
  avisoInicial?: string;
}

/**
 * Acceso en dos etapas: credenciales y, si la cuenta ya tiene segundo factor inscrito,
 * el codigo de la aplicacion de autenticacion.
 *
 * El caso de cuenta sin segundo factor no se resuelve aqui: Firebase completa el acceso y
 * es el enrutador quien deriva a la pantalla de inscripcion.
 *
 * Desde aqui tambien se pide el enlace para crear o cambiar la contraseña (F6). La respuesta
 * es la misma este o no el correo en la lista: no se revela quien tiene acceso.
 */
export function PantallaAcceso({ correoInicial = '', avisoInicial }: Props = {}) {
  const [modo, setModo] = useState<'credenciales' | 'enlace'>('credenciales');
  const [correo, setCorreo] = useState(correoInicial);
  const [contrasena, setContrasena] = useState('');
  const [codigo, setCodigo] = useState('');
  const [resolver, setResolver] = useState<MultiFactorResolver | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [detalle, setDetalle] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(avisoInicial ?? null);
  const [enviando, setEnviando] = useState(false);

  async function pedirEnlace(evento: React.FormEvent) {
    evento.preventDefault();
    setError(null);
    setDetalle(null);
    setAviso(null);
    setEnviando(true);
    try {
      const token = await obtenerTokenTurnstile();
      const r = await api.post<{ mensaje: string }>('/api/v1/publico/acceso/enlace', { email: correo.trim() }, token);
      setAviso(r.mensaje);
      setModo('credenciales');
    } catch (e) {
      setError(
        e instanceof ErrorApi || e instanceof ErrorTurnstile
          ? e.message
          : 'No se pudo enviar la solicitud. Inténtelo de nuevo.',
      );
    } finally {
      setEnviando(false);
    }
  }

  function cambiarModo(nuevo: 'credenciales' | 'enlace') {
    setModo(nuevo);
    setError(null);
    setDetalle(null);
    setAviso(null);
  }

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
      // El captcha va antes de enviar la contraseña: sin el, no se intenta. El token se entrega al
      // backend al terminar de entrar, para verificar la sesion (docs/specs/captcha-acceso.md).
      guardarTokenDeAcceso(await obtenerTokenTurnstile());
      const resultado = await acceder(correo.trim(), contrasena);
      if (resultado.estado === 'requiere_segundo_factor') {
        setResolver(resultado.resolver);
      }
      // En los otros dos casos el observador de sesion se encarga de la navegacion.
    } catch (e) {
      if (e instanceof ErrorTurnstile) {
        setError(e.message);
      } else {
        registrarFallo(e);
      }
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
      await resolverSegundoFactor(resolver, codigo);
      // Aceptado, queda gastado. Se anota despues de enviarlo y no antes: anotado antes, la
      // pantalla lo marcaba «ya usado» en rojo mientras se verificaba (28/09/2026). Un codigo
      // rechazado por incorrecto no se gasta, asi que no hay que anotarlo.
      registrarCodigo(codigo);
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
        {aviso && (
          <div className="aviso aviso-ok" role="status">
            {aviso}
          </div>
        )}

        {modo === 'enlace' && !resolver ? (
          <form onSubmit={pedirEnlace} className="formulario">
            <h2 className="titulo-acceso">Crear o cambiar la contraseña</h2>
            <p className="texto-ayuda">
              Escriba el correo con el que le dieron acceso. Si está autorizado, le enviaremos un enlace
              para crear su contraseña (la primera vez) o cambiarla (si la olvidó).
            </p>
            <label htmlFor="correo-enlace">Correo</label>
            <input
              id="correo-enlace"
              type="email"
              autoComplete="username"
              required
              autoFocus
              value={correo}
              onChange={(e) => setCorreo(e.target.value)}
              placeholder="nombre@empresa.com"
              disabled={enviando}
            />
            <button type="submit" className="boton boton-primario" disabled={enviando || !correo.trim()}>
              {enviando ? 'Enviando…' : 'Enviarme el enlace'}
            </button>
            <button type="button" className="boton boton-texto" onClick={() => cambiarModo('credenciales')}>
              Volver
            </button>
          </form>
        ) : !resolver ? (
          <form onSubmit={enviarCredenciales} className="formulario">
            <label htmlFor="correo">Correo</label>
            <input
              id="correo"
              type="email"
              autoComplete="username"
              required
              value={correo}
              onChange={(e) => setCorreo(e.target.value)}
              placeholder="nombre@empresa.com"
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
            <button type="button" className="boton boton-texto" onClick={() => cambiarModo('enlace')}>
              ¿Primera vez u olvidó su contraseña?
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
          Acceso restringido al personal y a las agencias autorizadas por DP World Logistics.
        </footer>
      </div>
    </div>
  );
}
