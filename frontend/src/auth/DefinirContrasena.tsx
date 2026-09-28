import { useEffect, useState } from 'react';
import { acceder, cerrarSesion, correoDelEnlace, definirContrasena, detalleTecnico, mensajeDeError } from '../firebase';
import { AvisoError } from '../componentes/AvisoError';
import { problemasDeContrasena } from './contrasena';

/**
 * Destino del enlace «cree su contraseña» que envia el servidor (F6).
 *
 * El enlace trae el codigo de un solo uso de Firebase. Se comprueba al abrir —para no hacer
 * escribir una contraseña con un enlace caducado— y, al guardarla, se entra directamente: una
 * cuenta nueva pasa a inscribir el segundo factor sin volver a teclear nada; una que ya lo tenia
 * cae en la pantalla de acceso con el correo puesto para dar el codigo.
 *
 * App la muestra antes que cualquier otra pantalla mientras dure; asi el cierre y la apertura de
 * sesion de en medio no la desmontan a mitad.
 */
export interface SalidaDelEnlace {
  correo: string;
  aviso: string;
}

export function DefinirContrasena({
  codigo,
  alSalir,
}: {
  codigo: string;
  /** Vuelve a la aplicacion; con datos, la pantalla de acceso los muestra. */
  alSalir: (salida?: SalidaDelEnlace) => void;
}) {
  const [correo, setCorreo] = useState<string | null>(null);
  const [comprobando, setComprobando] = useState(true);
  const [contrasena, setContrasena] = useState('');
  const [repetida, setRepetida] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [detalle, setDetalle] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  useEffect(() => {
    let vigente = true;
    correoDelEnlace(codigo)
      .then((c) => vigente && setCorreo(c))
      .catch((e) => {
        if (!vigente) return;
        setError(mensajeDeError(e));
        setDetalle(detalleTecnico(e));
      })
      .finally(() => vigente && setComprobando(false));
    return () => {
      vigente = false;
    };
  }, [codigo]);

  async function guardar(evento: React.FormEvent) {
    evento.preventDefault();
    if (!correo) return;
    setError(null);
    setDetalle(null);
    setEnviando(true);
    try {
      await definirContrasena(codigo, contrasena);
    } catch (e) {
      setError(mensajeDeError(e));
      setDetalle(detalleTecnico(e));
      setEnviando(false);
      return;
    }
    try {
      // Una sesion de otra persona en este navegador no debe mezclarse con la nueva.
      await cerrarSesion();
      const r = await acceder(correo, contrasena);
      // Sin segundo factor, el observador de sesion ya lleva a inscribirlo. Con el, hace falta el
      // codigo: se pasa a la pantalla de acceso con el correo puesto.
      alSalir(
        r.estado === 'requiere_segundo_factor'
          ? { correo, aviso: 'Contraseña guardada. Entre con ella y el código de su aplicación de autenticación.' }
          : undefined,
      );
    } catch {
      alSalir({ correo, aviso: 'Contraseña guardada. Ya puede entrar con ella.' });
    }
  }

  const problemas = problemasDeContrasena(contrasena);
  const noCoinciden = repetida.length > 0 && repetida !== contrasena;

  return (
    <div className="pantalla-centrada">
      <div className="tarjeta tarjeta-acceso">
        <header className="cabecera-marca">
          <h1>PayControl</h1>
          <p>Solicitudes de anticipo · DP World Logistics</p>
        </header>

        {error && <AvisoError mensaje={error} detalle={detalle} />}

        {comprobando ? (
          <div className="cargando">Comprobando el enlace…</div>
        ) : !correo ? (
          <div className="formulario">
            <button type="button" className="boton boton-primario" onClick={() => alSalir()}>
              Ir a la pantalla de acceso
            </button>
          </div>
        ) : (
          <form onSubmit={guardar} className="formulario">
            <h2 className="titulo-acceso">Cree su contraseña</h2>
            <p className="texto-ayuda">
              Para <strong>{correo}</strong>. Después configurará la verificación en dos pasos con una
              aplicación de autenticación en su teléfono.
            </p>

            <label htmlFor="nueva">Contraseña nueva</label>
            <input
              id="nueva"
              type="password"
              autoComplete="new-password"
              required
              autoFocus
              value={contrasena}
              onChange={(e) => setContrasena(e.target.value)}
              disabled={enviando}
            />
            <p className={'texto-ayuda' + (contrasena && problemas.length ? ' texto-aviso' : '')}>
              {contrasena && problemas.length === 0
                ? 'Cumple los requisitos.'
                : 'Use al menos 10 caracteres, con letras y números.'}
            </p>

            <label htmlFor="repetida">Repita la contraseña</label>
            <input
              id="repetida"
              type="password"
              autoComplete="new-password"
              required
              value={repetida}
              onChange={(e) => setRepetida(e.target.value)}
              disabled={enviando}
            />
            {noCoinciden && <p className="texto-ayuda texto-aviso">Las dos contraseñas no coinciden.</p>}

            <button
              type="submit"
              className="boton boton-primario"
              disabled={enviando || problemas.length > 0 || repetida !== contrasena}
            >
              {enviando ? 'Guardando…' : 'Guardar y entrar'}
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
