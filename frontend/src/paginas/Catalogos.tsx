import { useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { AltaCatalogo, Beneficiario, ResultadoBusqueda } from '../api/tipos';

/**
 * Alta de beneficiarios y clientes en LISTA DE CUENTAS BANCARIAS.
 *
 * Disponible para cualquier usuario. Sustituye a desplazarse por la lista de SharePoint buscando
 * una celda libre: el backend escribe en el mismo sitio donde se hacía a mano.
 *
 * Mientras se escribe se muestran los parecidos que ya existen. El duplicado es el error típico
 * (la misma empresa con otra grafía) y verlo antes de enviar lo evita mejor que un rechazo.
 */

export function Catalogos() {
  return (
    <div className="catalogos">
      <div className="cabecera-formulario">
        <div>
          <h2>Beneficiarios y clientes</h2>
          <p className="texto-ayuda">
            Si el beneficiario o el cliente no aparece en el formulario, regístrelo aquí y podrá
            elegirlo al momento. Tesorería y Contabilidad lo revisan antes de realizar el pago.
          </p>
        </div>
      </div>
      <AltaBeneficiario />
      <AltaCliente />
    </div>
  );
}

/** Coincidencias existentes para un texto, con retardo para no consultar en cada tecla. */
function useParecidos<T>(ruta: string, texto: string, minimo: number, recarga: number): T[] {
  const [items, setItems] = useState<T[]>([]);
  useEffect(() => {
    const q = texto.trim();
    if (q.length < minimo) {
      setItems([]);
      return;
    }
    const control = new AbortController();
    const reloj = setTimeout(() => {
      api
        .get<ResultadoBusqueda<T>>(`${ruta}?q=${encodeURIComponent(q)}&limite=6`, control.signal)
        .then((r) => setItems(r.items))
        .catch(() => setItems([]));
    }, 300);
    return () => {
      clearTimeout(reloj);
      control.abort();
    };
  }, [ruta, texto, minimo, recarga]);
  return items;
}

function AltaBeneficiario() {
  const [razonSocial, setRazonSocial] = useState('');
  const [ruc, setRuc] = useState('');
  const [enviando, setEnviando] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [errores, setErrores] = useState<Record<string, string>>({});
  const [exito, setExito] = useState<string | null>(null);
  const [recarga, setRecarga] = useState(0);

  const porNombre = useParecidos<Beneficiario>('/api/v1/catalogos/beneficiarios', razonSocial, 3, recarga);
  const porRuc = useParecidos<Beneficiario>(
    '/api/v1/catalogos/beneficiarios',
    ruc.length === 11 ? ruc : '',
    11,
    recarga,
  );
  const parecidos = [...porRuc, ...porNombre.filter((b) => !porRuc.some((r) => r.id === b.id))];

  async function enviar(evento: React.FormEvent) {
    evento.preventDefault();
    setError(null);
    setExito(null);
    const fallos: Record<string, string> = {};
    if (razonSocial.trim().length < 3) fallos.razonSocial = 'Indique la razón social';
    if (!/^\d{11}$/.test(ruc)) fallos.ruc = 'El RUC debe tener 11 dígitos';
    setErrores(fallos);
    if (Object.keys(fallos).length > 0) return;

    setEnviando(true);
    try {
      const alta = await api.post<AltaCatalogo>('/api/v1/catalogos/beneficiarios', {
        razonSocial: razonSocial.trim(),
        ruc,
      });
      setExito(
        `«${alta.valor}» quedó registrado en la lista de cuentas bancarias` +
          `${alta.filaNueva ? ' (en una fila nueva)' : ''}. Ya puede elegirlo en el formulario.`,
      );
      setRazonSocial('');
      setRuc('');
      setRecarga((n) => n + 1);
    } catch (e) {
      if (e instanceof ErrorApi) {
        setError(e.message);
        if (e.campos) setErrores(e.campos);
      } else {
        setError('No se pudo registrar el beneficiario.');
      }
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="tarjeta" onSubmit={enviar}>
      <h3>Nuevo beneficiario</h3>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {exito && <div className="aviso aviso-ok">{exito}</div>}

      <div className="rejilla-campos">
        <div className={`campo campo-ancho${errores.razonSocial ? ' campo-con-error' : ''}`}>
          <label htmlFor="b-razon">
            Razón social<span className="obligatorio"> *</span>
          </label>
          <input
            id="b-razon"
            value={razonSocial}
            onChange={(e) => setRazonSocial(e.target.value)}
            maxLength={255}
            autoComplete="off"
          />
          {errores.razonSocial && <span className="mensaje-error">{errores.razonSocial}</span>}
        </div>
        <div className={`campo${errores.ruc ? ' campo-con-error' : ''}`}>
          <label htmlFor="b-ruc">
            RUC<span className="obligatorio"> *</span>
          </label>
          <input
            id="b-ruc"
            value={ruc}
            onChange={(e) => setRuc(e.target.value.replace(/\D/g, '').slice(0, 11))}
            inputMode="numeric"
            placeholder="11 dígitos"
            autoComplete="off"
          />
          {errores.ruc && <span className="mensaje-error">{errores.ruc}</span>}
        </div>
      </div>

      {parecidos.length > 0 && (
        <div className="parecidos">
          <p className="texto-ayuda">Ya están en la lista y se parecen:</p>
          <ul>
            {parecidos.map((b) => (
              <li key={b.id}>
                <strong>{b.titulo}</strong>
                {b.ruc && <span className="buscador-detalle"> · RUC {b.ruc}</span>}
              </li>
            ))}
          </ul>
        </div>
      )}

      <button type="submit" className="boton boton-primario" disabled={enviando}>
        {enviando ? 'Registrando…' : 'Registrar beneficiario'}
      </button>
    </form>
  );
}

function AltaCliente() {
  const [razonSocial, setRazonSocial] = useState('');
  const [ruc, setRuc] = useState('');
  const [enviando, setEnviando] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [errores, setErrores] = useState<Record<string, string>>({});
  const [exito, setExito] = useState<string | null>(null);
  const [recarga, setRecarga] = useState(0);

  const porNombre = useParecidos<string>('/api/v1/catalogos/clientes', razonSocial, 3, recarga);
  const porRuc = useParecidos<string>('/api/v1/catalogos/clientes', ruc.length === 11 ? ruc : '', 11, recarga);
  const parecidos = [...new Set([...porRuc, ...porNombre])];
  const vistaPrevia = ruc.length === 11 && razonSocial.trim() ? `${ruc} - ${razonSocial.trim()}` : null;

  async function enviar(evento: React.FormEvent) {
    evento.preventDefault();
    setError(null);
    setExito(null);
    const fallos: Record<string, string> = {};
    if (razonSocial.trim().length < 2) fallos.razonSocial = 'Indique la razón social';
    if (!/^\d{11}$/.test(ruc)) fallos.ruc = 'El RUC debe tener 11 dígitos';
    setErrores(fallos);
    if (Object.keys(fallos).length > 0) return;

    setEnviando(true);
    try {
      const alta = await api.post<AltaCatalogo>('/api/v1/catalogos/clientes', {
        razonSocial: razonSocial.trim(),
        ruc,
      });
      setExito(
        `«${alta.valor}» quedó registrado en la lista de clientes` +
          `${alta.filaNueva ? ' (en una fila nueva)' : ''}. Ya puede elegirlo en el formulario.`,
      );
      setRazonSocial('');
      setRuc('');
      setRecarga((n) => n + 1);
    } catch (e) {
      if (e instanceof ErrorApi) {
        setError(e.message);
        if (e.campos) setErrores(e.campos);
      } else {
        setError('No se pudo registrar el cliente.');
      }
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="tarjeta" onSubmit={enviar}>
      <h3>Nuevo cliente</h3>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {exito && <div className="aviso aviso-ok">{exito}</div>}

      <div className="rejilla-campos">
        <div className={`campo campo-ancho${errores.razonSocial ? ' campo-con-error' : ''}`}>
          <label htmlFor="c-razon">
            Razón social<span className="obligatorio"> *</span>
          </label>
          <input
            id="c-razon"
            value={razonSocial}
            onChange={(e) => setRazonSocial(e.target.value)}
            maxLength={240}
            autoComplete="off"
          />
          {errores.razonSocial && <span className="mensaje-error">{errores.razonSocial}</span>}
        </div>
        <div className={`campo${errores.ruc ? ' campo-con-error' : ''}`}>
          <label htmlFor="c-ruc">
            RUC<span className="obligatorio"> *</span>
          </label>
          <input
            id="c-ruc"
            value={ruc}
            onChange={(e) => setRuc(e.target.value.replace(/\D/g, '').slice(0, 11))}
            inputMode="numeric"
            placeholder="11 dígitos"
            autoComplete="off"
          />
          {errores.ruc && <span className="mensaje-error">{errores.ruc}</span>}
        </div>
      </div>

      {vistaPrevia && (
        <p className="texto-ayuda">
          Se guardará en la lista como <strong>{vistaPrevia}</strong>
        </p>
      )}

      {parecidos.length > 0 && (
        <div className="parecidos">
          <p className="texto-ayuda">Ya están en la lista y se parecen:</p>
          <ul>
            {parecidos.map((c) => (
              <li key={c}>
                <strong>{c}</strong>
              </li>
            ))}
          </ul>
        </div>
      )}

      <button type="submit" className="boton boton-primario" disabled={enviando}>
        {enviando ? 'Registrando…' : 'Registrar cliente'}
      </button>
    </form>
  );
}
