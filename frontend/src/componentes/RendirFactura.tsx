import { useRef, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import { ErrorTurnstile, obtenerTokenTurnstile } from '../api/turnstile';
import type { AnalisisFactura, FilaHistorial } from '../api/tipos';

/**
 * Rendición de un anticipo: adjuntar las facturas y conciliarlas contra el importe y el BL.
 *
 * El backend responde en dos tiempos a propósito. `POST .../facturas` lee los PDF, suma los
 * totales y compara; si algo no cuadra devuelve `requiereConfirmacion` y deja el envío en
 * espera, sin escribir nada en SharePoint. Solo entonces se pide una confirmación explícita.
 *
 * Esa pausa es la diferencia con el flujo original, que recibía el importe y el BL como
 * parámetros y **no los usaba en ninguna acción**: escribía el total en Observaciones sin
 * compararlo con nada, así que una factura por otro importe entraba sin que nadie se enterase.
 * Aquí la discrepancia se muestra antes de confirmar, y quien confirma queda registrado.
 */

const MAX_ARCHIVOS = 10;
const MAX_BYTES = 15 * 1024 * 1024;

export function RendirFactura({
  fila,
  alTerminar,
  alCancelar,
}: {
  /** Solo lo que hace falta: se usa desde Historial y desde la bandeja de Costos. */
  fila: Pick<FilaHistorial, 'id' | 'codigoAnticipo' | 'moneda'>;
  /** Con el mensaje del servidor cuando la rendición se completó: lo enseña quien abrió el panel. */
  alTerminar: (mensaje?: string) => void;
  /** Cierra el panel sin enviar nada. Antes no había salida: una vez abierto, había que rendir. */
  alCancelar: () => void;
}) {
  const [archivos, setArchivos] = useState<File[]>([]);
  const [analisis, setAnalisis] = useState<AnalisisFactura | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const [arrastrando, setArrastrando] = useState(false);
  const [comentario, setComentario] = useState('');
  const entradaRef = useRef<HTMLInputElement>(null);

  function agregar(nuevos: FileList | null) {
    if (!nuevos) return;
    setError(null);
    const validos: File[] = [];
    for (const f of Array.from(nuevos)) {
      // Se comprueba aquí por comodidad; el backend vuelve a validar la firma real del
      // fichero, porque la extensión y el tipo declarado los controla el navegador.
      const nombre = f.name.toLowerCase();
      if (!nombre.endsWith('.pdf') && !nombre.endsWith('.zip')) {
        setError(`"${f.name}" no es un PDF ni un .zip de facturas en PDF.`);
        continue;
      }
      if (f.size > MAX_BYTES) {
        setError(`"${f.name}" supera los 15 MB.`);
        continue;
      }
      validos.push(f);
    }
    setArchivos((previos) => {
      const juntos = [...previos];
      for (const f of validos) {
        if (!juntos.some((p) => p.name === f.name && p.size === f.size)) juntos.push(f);
      }
      if (juntos.length > MAX_ARCHIVOS) {
        setError(`Como máximo ${MAX_ARCHIVOS} archivos por envío.`);
        return juntos.slice(0, MAX_ARCHIVOS);
      }
      return juntos;
    });
  }

  async function enviar() {
    if (archivos.length === 0) return;
    setOcupado(true);
    setError(null);
    try {
      const formulario = new FormData();
      for (const f of archivos) formulario.append('archivos', f);
      if (comentario.trim()) formulario.append('comentario', comentario.trim());
      const token = await obtenerTokenTurnstile();
      const r = await api.subir<AnalisisFactura>(
        `/api/v1/anticipos/${fila.id}/facturas`,
        formulario,
        token,
      );
      setAnalisis(r);
      if (!r.requiereConfirmacion) alTerminar(r.mensaje);
    } catch (e) {
      setError(
        e instanceof ErrorApi || e instanceof ErrorTurnstile
          ? e.message
          : 'No se pudo procesar el envío.',
      );
    } finally {
      setOcupado(false);
    }
  }

  async function confirmar() {
    if (!analisis) return;
    setOcupado(true);
    setError(null);
    try {
      const r = await api.post<AnalisisFactura>(
        `/api/v1/anticipos/${fila.id}/facturas/${analisis.envioId}/confirmar`,
      );
      setAnalisis(r);
      alTerminar(r.mensaje);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo confirmar.');
    } finally {
      setOcupado(false);
    }
  }

  async function descartar() {
    if (!analisis) return;
    setOcupado(true);
    try {
      await api.borrar(`/api/v1/anticipos/${fila.id}/facturas/${analisis.envioId}`);
      setAnalisis(null);
      setArchivos([]);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo descartar.');
    } finally {
      setOcupado(false);
    }
  }

  // Envío ya cerrado: no hay nada que confirmar ni descartar.
  const cerrado = analisis != null && !analisis.requiereConfirmacion;

  return (
    <section className="rendicion">
      <h4>Rendir {fila.codigoAnticipo ?? `#${fila.id}`}</h4>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      {!analisis && (
        <>
          <div
            className={`zona-soltar${arrastrando ? ' activa' : ''}`}
            onDragOver={(e) => {
              e.preventDefault();
              setArrastrando(true);
            }}
            onDragLeave={() => setArrastrando(false)}
            onDrop={(e) => {
              e.preventDefault();
              setArrastrando(false);
              agregar(e.dataTransfer.files);
            }}
          >
            <p>
              Arrastre aquí las facturas (PDF o .zip) o{' '}
              <button
                type="button"
                className="boton boton-texto"
                onClick={() => entradaRef.current?.click()}
              >
                selecciónelas
              </button>
            </p>
            <p className="texto-ayuda">
              Hasta {MAX_ARCHIVOS} archivos de 15 MB. Puede subir un PDF por factura, un PDF con
              varias facturas dentro o un .zip con todas: se abren y se leen igual. De cada factura
              se extraen el importe, el número y el documento (BL/BK/HBL) para compararlos con el
              anticipo.
            </p>
            <input
              ref={entradaRef}
              type="file"
              accept="application/pdf,.pdf,application/zip,.zip"
              multiple
              hidden
              onChange={(e) => {
                agregar(e.target.files);
                e.target.value = '';
              }}
            />
          </div>

          {archivos.length > 0 && (
            <ul className="lista-archivos">
              {archivos.map((f) => (
                <li key={`${f.name}-${f.size}`}>
                  <span>{f.name}</span>
                  <span className="texto-ayuda">{(f.size / 1024).toFixed(0)} KB</span>
                  <button
                    type="button"
                    className="boton boton-texto"
                    onClick={() => setArchivos((p) => p.filter((x) => x !== f))}
                  >
                    quitar
                  </button>
                </li>
              ))}
            </ul>
          )}

          {/* Se manda con la subida y se guarda en el envío: si la conciliación pide confirmar,
              el comentario ya está en el servidor y no hay que volver a escribirlo. */}
          <div className="campo campo-comentario">
            <label htmlFor={`comentario-${fila.id}`}>
              Comentario <span className="texto-ayuda">(opcional)</span>
            </label>
            <textarea
              id={`comentario-${fila.id}`}
              rows={3}
              maxLength={1000}
              value={comentario}
              disabled={ocupado}
              onChange={(e) => setComentario(e.target.value)}
              placeholder="Por ejemplo: se reemplaza la factura anterior porque tenía el importe mal."
            />
            <span className="texto-ayuda">
              Queda en el historial del expediente; no se envía a SharePoint. {comentario.length}/1000
            </span>
          </div>

          <div className="acciones">
            <button
              type="button"
              className="boton boton-primario"
              disabled={archivos.length === 0 || ocupado}
              onClick={() => void enviar()}
            >
              {ocupado ? 'Analizando…' : 'Analizar y rendir'}
            </button>
            <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={alCancelar}>
              Cancelar
            </button>
          </div>
        </>
      )}

      {analisis && <ResumenAnalisis analisis={analisis} moneda={fila.moneda} />}

      {analisis?.requiereConfirmacion && (
        <div className="acciones">
          <button
            type="button"
            className="boton boton-primario"
            disabled={ocupado}
            onClick={() => void confirmar()}
          >
            {ocupado ? 'Confirmando…' : 'Rendir de todos modos'}
          </button>
          <button
            type="button"
            className="boton boton-secundario"
            disabled={ocupado}
            onClick={() => void descartar()}
          >
            Descartar y empezar de nuevo
          </button>
        </div>
      )}

      {cerrado && (
        <div className="acciones">
          <button type="button" className="boton boton-secundario" onClick={() => alTerminar()}>
            Cerrar
          </button>
        </div>
      )}
    </section>
  );
}

export function ResumenAnalisis({
  analisis,
  moneda,
}: {
  analisis: AnalisisFactura;
  moneda: string | null;
}) {
  const simbolo = moneda ?? '';
  const hayDiferencia = analisis.diferencia != null && Number(analisis.diferencia) !== 0;

  return (
    <div className={`analisis ${analisis.requiereConfirmacion ? 'analisis-aviso' : 'analisis-ok'}`}>
      <p className="analisis-mensaje">{analisis.mensaje}</p>

      <dl className="detalle-anticipo">
        <Dato etiqueta="Archivos leídos" valor={String(analisis.archivos)} />
        <Dato etiqueta="Importe del anticipo" valor={importe(simbolo, analisis.importeAnticipo)} />
        <Dato etiqueta="Total facturado" valor={importe(simbolo, analisis.totalFacturado)} />
        {hayDiferencia && (
          <Dato etiqueta="Diferencia" valor={importe(simbolo, analisis.diferencia)} />
        )}
        <Dato
          etiqueta="Nº de factura"
          valor={analisis.numerosFactura.length > 0 ? analisis.numerosFactura.join(', ') : null}
        />
        <Dato
          etiqueta="Documentos del anticipo"
          valor={
            analisis.referenciasAnticipo.length > 0 ? analisis.referenciasAnticipo.join(', ') : null
          }
        />
      </dl>

      {analisis.veces > 1 && (
        <p className="texto-ayuda">
          El total facturado equivale a <strong>{analisis.veces} veces</strong> el importe del
          anticipo, que es un múltiplo exacto y se da por bueno.
        </p>
      )}

      {analisis.facturas.length > 0 && (
        <div className="contenedor-tabla">
          <table className="tabla-facturas">
            <thead>
              <tr>
                <th scope="col">Archivo</th>
                <th scope="col">Nº de factura</th>
                <th scope="col">Importe</th>
                <th scope="col">Documento</th>
                <th scope="col" className="columna-coincide">En el anticipo</th>
              </tr>
            </thead>
            <tbody>
              {analisis.facturas.map((f, i) => (
                <tr key={`${f.archivo}-${f.numero ?? i}`}>
                  <td>
                    <span className="nombre-archivo" title={f.archivo}>
                      {f.archivo}
                    </span>
                    {f.contenedor && <div className="texto-ayuda">de {f.contenedor}</div>}
                  </td>
                  <td>{f.numero ?? '—'}</td>
                  <td>{importe(simbolo, f.total) ?? '—'}</td>
                  <td>{f.referencia ?? '—'}</td>
                  {/* Columna propia: pegado al documento, el chip saltaba de línea según lo
                      largo del BL y la tabla se veía movida. */}
                  <td className="columna-coincide">
                    {f.referencia ? (
                      <span className={`chip ${f.referenciaCoincide ? 'chip-ok' : 'chip-pendiente'}`}>
                        {f.referenciaCoincide ? 'Coincide' : 'No figura'}
                      </span>
                    ) : (
                      '—'
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {analisis.avisos.length > 0 && (
        <ul className="lista-discrepancias">
          {analisis.avisos.map((a, i) => (
            <li key={`aviso-${i}`}>
              <span className="chip">Archivos</span> {a}
            </li>
          ))}
        </ul>
      )}

      {analisis.discrepancias.length > 0 && (
        <>
          <p className="texto-ayuda">
            Revise esto antes de confirmar. Rendir con diferencias queda registrado a su nombre.
          </p>
          <ul className="lista-discrepancias">
            {analisis.discrepancias.map((d, i) => (
              <li key={`${d.tipo}-${i}`}>
                <span className="chip chip-pendiente">{ETIQUETA_TIPO[d.tipo] ?? d.tipo}</span>{' '}
                {d.mensaje}
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
}

const ETIQUETA_TIPO: Record<string, string> = {
  MONTO: 'Importe',
  BL: 'Referencia',
  LECTURA: 'Lectura',
  SIN_MONTO: 'Sin importe',
};

/** El backend omite los nulos, así que un campo vacío llega como `undefined`. */
function importe(moneda: string, valor: number | null): string | null {
  if (valor == null) return null;
  return `${moneda} ${Number(valor).toFixed(2)}`;
}

function Dato({ etiqueta, valor }: { etiqueta: string; valor: string | null }) {
  return (
    <div>
      <dt>{etiqueta}</dt>
      <dd>{valor ?? '—'}</dd>
    </div>
  );
}
