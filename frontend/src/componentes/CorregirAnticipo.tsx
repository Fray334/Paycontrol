import { useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { FilaHistorial } from '../api/tipos';

/**
 * Corrección de un anticipo devuelto por Costos, y respuesta a la observación.
 *
 * Los campos que definen el pago —importe, moneda, beneficiario, RUC, cuenta— y los de la cadena
 * de aprobación se muestran, pero bloqueados: cambiarlos convertiría el registro en algo distinto
 * de lo que se aprobó y se pagó. Quien impide el cambio es el servidor; aquí solo se refleja, para
 * que quien corrige entienda por qué no puede tocarlos.
 */
export function CorregirAnticipo({
  fila,
  alTerminar,
  alCancelar,
}: {
  fila: FilaHistorial;
  alTerminar: () => void;
  alCancelar: () => void;
}) {
  const [concepto, setConcepto] = useState(fila.concepto ?? '');
  const [tipoOperacion, setTipoOperacion] = useState(fila.tipoOperacion ?? '');
  const [referenciaBl, setReferenciaBl] = useState(fila.referenciaBl ?? '');
  const [referenciaBk, setReferenciaBk] = useState(fila.referenciaBk ?? '');
  const [cliente, setCliente] = useState(fila.cliente ?? '');
  const [sede, setSede] = useState(fila.sede ?? '');
  const [comentario, setComentario] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);

  async function guardar() {
    setOcupado(true);
    setError(null);
    try {
      await api.post(`/api/v1/anticipos/${fila.id}/edicion`, {
        concepto,
        tipoOperacion,
        referenciaBl,
        referenciaBk,
        cliente,
        sede,
        comentario,
      });
      alTerminar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudieron guardar los cambios.');
    } finally {
      setOcupado(false);
    }
  }

  return (
    <section className="rendicion">
      <h4>Corregir {fila.codigoAnticipo ?? `#${fila.id}`}</h4>
      <p className="texto-ayuda">
        Corrija los datos que Costos observó. El importe, la moneda, el beneficiario, su RUC, la
        cuenta y la cadena de aprobación no se pueden cambiar: describen el pago que ya se hizo y
        quién lo aprobó.
      </p>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      <div className="campos-correccion">
        <Campo etiqueta="Concepto" valor={concepto} alCambiar={setConcepto} ocupado={ocupado} />
        <Campo
          etiqueta="Tipo de operación"
          valor={tipoOperacion}
          alCambiar={setTipoOperacion}
          ocupado={ocupado}
        />
        <Campo etiqueta="BL / Referencia" valor={referenciaBl} alCambiar={setReferenciaBl} ocupado={ocupado} />
        <Campo etiqueta="BK / Línea de budget" valor={referenciaBk} alCambiar={setReferenciaBk} ocupado={ocupado} />
        <Campo etiqueta="Cliente" valor={cliente} alCambiar={setCliente} ocupado={ocupado} />
        <div className="campo">
          <label htmlFor={`sede-${fila.id}`}>Sede</label>
          <select
            id={`sede-${fila.id}`}
            value={sede}
            disabled={ocupado}
            onChange={(e) => setSede(e.target.value)}
          >
            <option value="">—</option>
            <option value="CLL">CLL · Callao</option>
            <option value="PAI">PAI · Paita</option>
          </select>
        </div>
      </div>

      <details className="bloqueados">
        <summary>Datos que no se pueden cambiar</summary>
        <dl className="detalle-anticipo">
          <Bloqueado etiqueta="Importe" valor={fila.importe == null ? null : `${fila.moneda ?? ''} ${Number(fila.importe).toFixed(2)}`} />
          <Bloqueado etiqueta="Beneficiario" valor={fila.razonSocial} />
          <Bloqueado etiqueta="RUC" valor={fila.rucBeneficiario} />
          <Bloqueado etiqueta="Aprobación" valor={fila.statusAprob} />
        </dl>
      </details>

      <div className="campo campo-comentario">
        <label htmlFor={`cc-${fila.id}`}>
          Comentario para Costos <span className="texto-ayuda">(opcional)</span>
        </label>
        <textarea
          id={`cc-${fila.id}`}
          rows={3}
          maxLength={1000}
          value={comentario}
          disabled={ocupado}
          onChange={(e) => setComentario(e.target.value)}
          placeholder="Por ejemplo: el BL estaba mal escrito, se corrigió con el del conocimiento de embarque."
        />
      </div>

      <div className="acciones">
        <button type="button" className="boton boton-primario" disabled={ocupado} onClick={() => void guardar()}>
          {ocupado ? 'Guardando…' : 'Guardar correcciones'}
        </button>
        <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={alCancelar}>
          Cancelar
        </button>
      </div>
    </section>
  );
}

/** Responder a Costos sin adjuntar una factura nueva. */
export function ResponderObservacion({
  fila,
  alTerminar,
  alCancelar,
}: {
  fila: FilaHistorial;
  alTerminar: () => void;
  alCancelar: () => void;
}) {
  const [comentario, setComentario] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);

  async function enviar() {
    setOcupado(true);
    setError(null);
    try {
      await api.post(`/api/v1/anticipos/${fila.id}/responder`, { comentario: comentario.trim() });
      alTerminar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo enviar la respuesta.');
    } finally {
      setOcupado(false);
    }
  }

  return (
    <section className="rendicion">
      <h4>Responder a Costos</h4>
      <p className="texto-ayuda">
        Use esto cuando la factura que ya adjuntó sea la correcta y baste una explicación. El
        expediente vuelve a Costos con su respuesta.
      </p>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      <div className="campo campo-comentario">
        <label htmlFor={`resp-${fila.id}`}>Respuesta</label>
        <textarea
          id={`resp-${fila.id}`}
          rows={4}
          maxLength={1000}
          value={comentario}
          disabled={ocupado}
          onChange={(e) => setComentario(e.target.value)}
          placeholder="Explique por qué la factura adjunta es la que corresponde."
        />
        <span className="texto-ayuda">{comentario.trim().length}/1000 · mínimo 10 caracteres</span>
      </div>

      <div className="acciones">
        <button
          type="button"
          className="boton boton-primario"
          disabled={ocupado || comentario.trim().length < 10}
          onClick={() => void enviar()}
        >
          {ocupado ? 'Enviando…' : 'Enviar respuesta'}
        </button>
        <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={alCancelar}>
          Cancelar
        </button>
      </div>
    </section>
  );
}

function Campo({
  etiqueta,
  valor,
  alCambiar,
  ocupado,
}: {
  etiqueta: string;
  valor: string;
  alCambiar: (v: string) => void;
  ocupado: boolean;
}) {
  const id = `c-${etiqueta.replace(/\s+/g, '-').toLowerCase()}`;
  return (
    <div className="campo">
      <label htmlFor={id}>{etiqueta}</label>
      <input id={id} type="text" value={valor} disabled={ocupado} onChange={(e) => alCambiar(e.target.value)} />
    </div>
  );
}

function Bloqueado({ etiqueta, valor }: { etiqueta: string; valor: string | null }) {
  return (
    <div>
      <dt>{etiqueta}</dt>
      <dd>{valor && valor.trim() !== '' ? valor : '—'}</dd>
    </div>
  );
}
