import { useEffect, useRef, useState } from 'react';
import type { TotpSecret } from 'firebase/auth';
import QRCode from 'qrcode';
import { detalleTecnico, generarSecretoTotp, inscribirTotp, mensajeDeError } from '../firebase';
import { AvisoError } from '../componentes/AvisoError';
import { ContadorCodigo } from '../componentes/ContadorCodigo';
import { codigoYaUsado, registrarCodigo } from './codigosUsados';
import { useSesion } from './SesionContexto';

/**
 * Inscripcion del segundo factor.
 *
 * El secreto se genera en el dispositivo del usuario y solo el conoce la clave: por eso un
 * administrador no puede inscribirlo en su nombre, unicamente habilitar TOTP en el proyecto.
 *
 * El QR se dibuja en local con la libreria incluida en el bundle. Usar un servicio externo
 * de generacion de QR enviaria el secreto TOTP a un tercero.
 */
export function InscribirSegundoFactor() {
  const { usuario, salir } = useSesion();

  const [secreto, setSecreto] = useState<TotpSecret | null>(null);
  const [imagenQr, setImagenQr] = useState<string | null>(null);
  const [claveManual, setClaveManual] = useState('');
  const [codigo, setCodigo] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [detalle, setDetalle] = useState<string | null>(null);
  const [preparando, setPreparando] = useState(true);
  const [enviando, setEnviando] = useState(false);
  const [inscrito, setInscrito] = useState(false);

  /**
   * Peticion del secreto, compartida entre montajes.
   *
   * Se guarda la PROMESA, no una bandera de "ya pedido". En desarrollo React monta el
   * componente dos veces a proposito: con una bandera, el primer montaje pedia el secreto
   * pero descartaba el resultado al desmontarse, y el segundo salia antes de pedirlo, de
   * modo que el QR no aparecia nunca. Guardando la promesa, el segundo montaje se engancha
   * al mismo resultado y `generarSecretoTotp` —que crea una sesion de inscripcion en el
   * servidor— se ejecuta una sola vez.
   */
  const peticionDelSecreto = useRef<ReturnType<typeof generarSecretoTotp> | null>(null);

  useEffect(() => {
    let cancelado = false;

    async function preparar() {
      if (!usuario) return;
      if (!peticionDelSecreto.current) {
        peticionDelSecreto.current = generarSecretoTotp(usuario);
      }
      try {
        const { secreto: nuevo, urlQr, claveManual: clave } = await peticionDelSecreto.current;
        const imagen = await QRCode.toDataURL(urlQr, { width: 220, margin: 1 });
        if (cancelado) return;
        setSecreto(nuevo);
        setImagenQr(imagen);
        setClaveManual(clave);
      } catch (e) {
        // Si fallo, se olvida la promesa para que un reintento pueda pedir otro secreto.
        peticionDelSecreto.current = null;
        if (!cancelado) {
          setError(mensajeDeError(e));
          setDetalle(detalleTecnico(e));
          console.error('[inscripcion]', detalleTecnico(e), e);
        }
      } finally {
        if (!cancelado) setPreparando(false);
      }
    }

    void preparar();
    return () => {
      cancelado = true;
    };
  }, [usuario]);

  async function confirmar(evento: React.FormEvent) {
    evento.preventDefault();
    if (!usuario || !secreto) return;
    setError(null);
    setDetalle(null);
    setEnviando(true);
    try {
      await inscribirTotp(usuario, secreto, codigo);
      // Aceptado, queda gastado. Anotarlo evita que la pantalla de acceso, que aparece segundos
      // despues, lo acepte de nuevo. Se anota despues y no antes: anotado al enviar, la propia
      // pantalla lo marcaba «ya usado» en rojo mientras se verificaba (28/09/2026).
      registrarCodigo(codigo);
      // Firebase REVOCA los tokens existentes al inscribir un segundo factor, y el backend
      // los rechaza con REVOKED_ID_TOKEN. Ademas, el token actual se emitio sin el claim
      // sign_in_second_factor porque la sesion se inicio solo con contrasena. Renovarlo no
      // arregla ninguna de las dos cosas: hace falta una sesion nueva.
      setInscrito(true);
    } catch (e) {
      setError(mensajeDeError(e));
      setDetalle(detalleTecnico(e));
      console.error('[inscripcion]', detalleTecnico(e), e);
      setCodigo('');
    } finally {
      setEnviando(false);
    }
  }

  if (inscrito) {
    return (
      <div className="pantalla-centrada">
        <div className="tarjeta tarjeta-acceso tarjeta-exito">
          <div className="marca-exito" aria-hidden="true">
            ✓
          </div>
          <header className="cabecera-marca">
            <h1>Segundo factor activado</h1>
            <p>{usuario?.email}</p>
          </header>

          <p className="texto-ayuda">
            Al activar el segundo factor se cierran las sesiones anteriores, así que hay que
            volver a entrar. Esto ocurre una sola vez.
          </p>

          <ol className="pasos pasos-siguientes">
            <li>Pulse «Volver a iniciar sesión».</li>
            <li>Introduzca su correo y contraseña.</li>
            <li>
              Abra su aplicación de autenticación y escriba el código de{' '}
              <strong>PayControl</strong>. Si está a punto de cambiar, espere al siguiente:
              cada código sirve una sola vez.
            </li>
          </ol>

          <button type="button" className="boton boton-primario" onClick={() => void salir()}>
            Volver a iniciar sesión
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="pantalla-centrada">
      <div className="tarjeta tarjeta-acceso">
        <header className="cabecera-marca">
          <h1>Configure su segundo factor</h1>
          <p>Es obligatorio para acceder a PayControl.</p>
        </header>

        {error && <AvisoError mensaje={error} detalle={detalle} />}

        <ol className="pasos">
          <li>
            Instale <strong>Microsoft Authenticator</strong> o <strong>Google Authenticator</strong> en
            su teléfono.
          </li>
          <li>Escanee el código con la aplicación.</li>
          <li>Introduzca el código de 6 dígitos que aparezca.</li>
        </ol>

        <div className="contenedor-qr">
          {preparando && <p className="texto-ayuda">Generando código…</p>}
          {imagenQr && <img src={imagenQr} alt="Código QR para la aplicación de autenticación" />}
        </div>

        {claveManual && (
          <details className="detalle-clave">
            <summary>No puedo escanear el código</summary>
            <p className="texto-ayuda">
              Introduzca esta clave manualmente en su aplicación:
            </p>
            <code className="clave-manual">{claveManual}</code>
          </details>
        )}

        <form onSubmit={confirmar} className="formulario">
          <label htmlFor="codigo-inscripcion">Código de verificación</label>
          <input
            id="codigo-inscripcion"
            inputMode="numeric"
            autoComplete="one-time-code"
            pattern="[0-9]{6}"
            maxLength={6}
            required
            value={codigo}
            onChange={(e) => setCodigo(e.target.value.replace(/\D/g, ''))}
            className="entrada-codigo"
            disabled={preparando || enviando}
          />

          <ContadorCodigo avisoDeReuso={codigo.length === 6 && codigoYaUsado(codigo)} />

          <button
            type="submit"
            className="boton boton-primario"
            disabled={
              preparando ||
              enviando ||
              codigo.length !== 6 ||
              codigoYaUsado(codigo)
            }
          >
            {enviando ? 'Confirmando…' : 'Activar segundo factor'}
          </button>
        </form>

        <button type="button" className="boton boton-texto" onClick={() => void salir()}>
          Cerrar sesión
        </button>
      </div>
    </div>
  );
}
