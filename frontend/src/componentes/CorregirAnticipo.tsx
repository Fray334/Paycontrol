import { useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { FilaHistorial, OpcionesCorreccion } from '../api/tipos';
import { BuscadorCatalogo } from './BuscadorCatalogo';
import { ListaReferencias, unirReferencias } from './ListaReferencias';

/**
 * Corrección de un anticipo devuelto por Costos, y respuesta a la observación.
 *
 * Usa los mismos controles que el formulario de alta —concepto y tipo de operación como listas,
 * una casilla por BL o BK, cliente con buscador— y el servidor aplica las mismas reglas. Una
 * corrección con texto libre sería una puerta trasera para meter lo que el alta no deja poner.
 *
 * Las opciones las da el servidor para este anticipo concreto: dependen de su área, y así la
 * pantalla ofrece exactamente lo que después se acepta.
 *
 * Los campos del pago —importe, moneda, beneficiario, RUC, cuenta— y los de la cadena de
 * aprobación se muestran bloqueados; quien lo impide es el servidor.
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
  const [opciones, setOpciones] = useState<OpcionesCorreccion | null>(null);
  const [concepto, setConcepto] = useState('');
  const [conceptoPersonalizado, setConceptoPersonalizado] = useState('');
  const [tipoOperacion, setTipoOperacion] = useState(fila.tipoOperacion ?? '');
  const [referenciasBl, setReferenciasBl] = useState<string[]>(partir(fila.referenciaBl));
  const [referenciasBk, setReferenciasBk] = useState<string[]>(partir(fila.referenciaBk));
  const [cliente, setCliente] = useState(esNoAplica(fila.cliente) ? '' : (fila.cliente ?? ''));
  const [sede, setSede] = useState(fila.sede ?? '');
  const [comentario, setComentario] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [errores, setErrores] = useState<Record<string, string>>({});
  const [ocupado, setOcupado] = useState(false);

  useEffect(() => {
    const control = new AbortController();
    api
      .get<OpcionesCorreccion>(`/api/v1/anticipos/${fila.id}/edicion`, control.signal)
      .then((o) => {
        setOpciones(o);
        // Si el concepto actual es del catálogo se preselecciona; si no, es texto libre de un
        // concepto que lo admite, y se deja en su casilla.
        const actual = fila.concepto ?? '';
        const delCatalogo = o.conceptos.find((c) => c.etiqueta === actual);
        const libre = o.conceptos.find((c) => c.permiteTextoLibre);
        if (delCatalogo) {
          setConcepto(delCatalogo.etiqueta);
        } else if (libre && actual) {
          setConcepto(libre.etiqueta);
          setConceptoPersonalizado(actual);
        }
      })
      .catch((e) => {
        if ((e as Error).name === 'AbortError') return;
        setError(e instanceof ErrorApi ? e.message : 'No se pudieron cargar las opciones.');
      });
    return () => control.abort();
  }, [fila.id, fila.concepto]);

  const conceptoElegido = opciones?.conceptos.find((c) => c.etiqueta === concepto);

  function validar(): Record<string, string> {
    const fallos: Record<string, string> = {};
    if (!concepto) fallos.concepto = 'Seleccione el concepto';
    if (conceptoElegido?.permiteTextoLibre && !conceptoPersonalizado.trim()) {
      fallos.conceptoPersonalizado = 'Describa el concepto';
    }
    if (opciones?.pideTipoOperacion && !tipoOperacion) fallos.tipoOperacion = 'Seleccione el tipo de operación';
    if (!unirReferencias(referenciasBl)) fallos.referenciaBl = 'Indique al menos un BL';
    if (!sede) fallos.sede = 'Seleccione la sede';
    return fallos;
  }

  async function guardar() {
    const fallos = validar();
    setErrores(fallos);
    if (Object.keys(fallos).length > 0) return;

    setOcupado(true);
    setError(null);
    try {
      await api.post(`/api/v1/anticipos/${fila.id}/edicion`, {
        concepto,
        conceptoPersonalizado: conceptoElegido?.permiteTextoLibre ? conceptoPersonalizado : '',
        tipoOperacion: tipoOperacion || undefined,
        referenciaBl: unirReferencias(referenciasBl),
        referenciaBk: opciones?.ffww ? undefined : unirReferencias(referenciasBk),
        cliente: opciones?.ffww ? undefined : cliente,
        sede,
        comentario,
      });
      alTerminar();
    } catch (e) {
      if (e instanceof ErrorApi) {
        setError(e.message);
        if (e.campos) setErrores(e.campos);
      } else {
        setError('No se pudieron guardar los cambios.');
      }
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

      {!opciones && !error && <p className="texto-ayuda">Cargando opciones…</p>}

      {opciones && (
        <div className="campos-correccion">
          <Campo etiqueta="Sede" error={errores.sede}>
            <select value={sede} disabled={ocupado} onChange={(e) => setSede(e.target.value)}>
              <option value="">Seleccione…</option>
              {opciones.sedes.map((s) => (
                <option key={s} value={s}>
                  {s === 'CLL' ? 'CLL · Callao' : s === 'PAI' ? 'PAI · Paita' : s}
                </option>
              ))}
            </select>
          </Campo>

          <Campo etiqueta="Concepto" error={errores.concepto}>
            <select value={concepto} disabled={ocupado} onChange={(e) => setConcepto(e.target.value)}>
              <option value="">Seleccione…</option>
              {opciones.conceptos.map((c) => (
                <option key={c.etiqueta} value={c.etiqueta}>
                  {c.etiqueta}
                </option>
              ))}
            </select>
          </Campo>

          {conceptoElegido?.permiteTextoLibre && (
            <Campo etiqueta="Describa el concepto" error={errores.conceptoPersonalizado}>
              <input
                type="text"
                maxLength={200}
                value={conceptoPersonalizado}
                disabled={ocupado}
                onChange={(e) => setConceptoPersonalizado(e.target.value)}
              />
            </Campo>
          )}

          <Campo etiqueta="Tipo de operación" error={errores.tipoOperacion}>
            <select value={tipoOperacion} disabled={ocupado} onChange={(e) => setTipoOperacion(e.target.value)}>
              <option value="">Seleccione…</option>
              {opciones.tiposOperacion.map((t) => (
                <option key={t} value={t}>
                  {t}
                </option>
              ))}
            </select>
          </Campo>

          <Campo etiqueta="BL" error={errores.referenciaBl} ancho>
            <ListaReferencias
              etiqueta="BL"
              valores={referenciasBl}
              alCambiar={setReferenciasBl}
              deshabilitado={ocupado}
            />
          </Campo>

          {!opciones.ffww && (
            <Campo etiqueta="BK" error={errores.referenciaBk} ancho>
              <ListaReferencias
                etiqueta="BK"
                valores={referenciasBk}
                alCambiar={setReferenciasBk}
                deshabilitado={ocupado}
              />
            </Campo>
          )}

          {!opciones.ffww && (
            <Campo etiqueta="Cliente" error={errores.cliente} ancho>
              <BuscadorCatalogo<string>
                ruta="/api/v1/catalogos/clientes"
                valor={cliente}
                alCambiar={(texto) => setCliente(texto)}
                textoDe={(c) => c}
                marcador="Escriba para buscar entre los clientes…"
                deshabilitado={ocupado}
              />
            </Campo>
          )}
        </div>
      )}

      <details className="bloqueados">
        <summary>Datos que no se pueden cambiar</summary>
        <dl className="detalle-anticipo">
          <Bloqueado
            etiqueta="Importe"
            valor={fila.importe == null ? null : `${fila.moneda ?? ''} ${Number(fila.importe).toFixed(2)}`}
          />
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
        <button
          type="button"
          className="boton boton-primario"
          disabled={ocupado || !opciones}
          onClick={() => void guardar()}
        >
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

/** SharePoint guarda varios BL en un solo texto separados por « - ». */
function partir(valor: string | null): string[] {
  if (!valor || esNoAplica(valor)) return [''];
  const partes = valor.split(/\s+-\s+/).map((p) => p.trim()).filter(Boolean);
  return partes.length > 0 ? partes : [''];
}

function esNoAplica(valor: string | null): boolean {
  return (valor ?? '').trim().toUpperCase() === 'NO APLICA';
}

function Campo({
  etiqueta,
  error,
  ancho,
  children,
}: {
  etiqueta: string;
  error?: string;
  ancho?: boolean;
  children: React.ReactNode;
}) {
  return (
    <div className={`campo${ancho ? ' campo-ancho' : ''}${error ? ' campo-con-error' : ''}`}>
      <label>{etiqueta}</label>
      {children}
      {error && <span className="mensaje-error">{error}</span>}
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
