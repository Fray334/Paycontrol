import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { EstadoRebusquedaIntegral, PruebaIntegral } from '../api/tipos';

/**
 * Integrales faltantes: la búsqueda masiva y un probador de referencias.
 *
 * La pasada corre en el servidor y puede durar minutos, así que aquí solo se arranca y se
 * consulta cada pocos segundos. Salir de la pantalla no la detiene.
 */
export function PanelIntegrales() {
  const [estado, setEstado] = useState<EstadoRebusquedaIntegral | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pidiendo, setPidiendo] = useState(false);

  const consultar = useCallback(async () => {
    try {
      setEstado(await api.get<EstadoRebusquedaIntegral>('/api/v1/admin/integral/rebusqueda'));
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo consultar la búsqueda de Integrales.');
    }
  }, []);

  useEffect(() => {
    void consultar();
  }, [consultar]);

  const enCurso = estado?.enCurso ?? false;
  useEffect(() => {
    if (!enCurso) return;
    const reloj = setInterval(() => void consultar(), 3000);
    return () => clearInterval(reloj);
  }, [enCurso, consultar]);

  async function accion(ruta: string) {
    setPidiendo(true);
    setError(null);
    try {
      setEstado(await api.post<EstadoRebusquedaIntegral>(ruta));
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo completar la acción.');
    } finally {
      setPidiendo(false);
    }
  }

  const candidatos = estado ? estado.sinIntegral + estado.posiblesIncompletos : 0;

  return (
    <div className="tarjeta">
      <h3>Integrales faltantes</h3>
      <p className="texto-ayuda">
        Busca en el cubo cada BL y BK de las columnas Referencia y REFERENCIA_BK, aunque estén
        concatenados, en las dos hojas. Solo añade: conserva los Integrales que ya había y agrega
        los que falten, unidos con « - ».
      </p>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      <div className="barra-acciones">
        <span>
          {estado == null ? (
            'Consultando…'
          ) : (
            <>
              <strong>{estado.sinIntegral.toLocaleString('es-PE')}</strong> sin Integral ·{' '}
              <strong>{estado.posiblesIncompletos.toLocaleString('es-PE')}</strong> con varios BL/BK y
              menos Integrales que documentos
            </>
          )}
        </span>
        {enCurso ? (
          <button
            type="button"
            className="boton boton-secundario"
            disabled={pidiendo}
            onClick={() => void accion('/api/v1/admin/integral/rebusqueda/cancelar')}
          >
            Detener
          </button>
        ) : (
          <button
            type="button"
            className="boton boton-primario"
            disabled={pidiendo || estado == null || candidatos === 0}
            onClick={() => {
              if (
                !confirm(
                  'Se leerán el cubo y la lista de anticipos, y se escribirán en SharePoint los ' +
                    'Integrales que falten, de los anticipos más recientes a los más antiguos. ' +
                    '¿Continuar?',
                )
              )
                return;
              void accion('/api/v1/admin/integral/rebusqueda');
            }}
          >
            Volver a buscar Integral
          </button>
        )}
      </div>

      {estado && estado.fase !== 'INACTIVA' && (
        <>
          <p className="texto-ayuda">
            <strong>{ETIQUETA_FASE[estado.fase]}</strong>
            {estado.mensaje ? ` — ${estado.mensaje}` : ''}
            {estado.total > 0 &&
              ` · ${estado.revisados} de ${estado.total} revisados · ${estado.completados} completados · ` +
                `${estado.sinCoincidencia} sin coincidencia · ${estado.yaCompletos} ya estaban completos · ` +
                `${estado.omitidos} omitidos · ${estado.errores} con error`}
            {estado.iniciadoPor ? ` · ${estado.iniciadoPor}` : ''}
            {` · ${formatearMomento(estado.iniciadoEn)}`}
            {estado.terminadoEn ? ` → ${formatearMomento(estado.terminadoEn)}` : ''}
          </p>
          {estado.total > 0 && (
            <progress
              className="progreso-rebusqueda"
              max={estado.total}
              value={estado.revisados}
              aria-label="Progreso de la búsqueda"
            />
          )}

          {estado.ultimos.length > 0 && (
            <div className="contenedor-tabla">
              <table className="tabla-historial">
                <thead>
                  <tr>
                    <th scope="col">Anticipo</th>
                    <th scope="col">Antes</th>
                    <th scope="col">Ahora</th>
                    <th scope="col">Encontrado con</th>
                  </tr>
                </thead>
                <tbody>
                  {estado.ultimos.map((h) => (
                    <tr key={h.anticipoSpId}>
                      <td>{h.codigoAnticipo ?? `#${h.anticipoSpId}`}</td>
                      <td>{h.anterior ?? '—'}</td>
                      <td>{h.integral}</td>
                      <td className="celda-detalle">
                        {h.detalle.map((d) => (
                          <div key={d}>{d}</div>
                        ))}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}

      <ProbarReferencias />
    </div>
  );
}

const ETIQUETA_FASE: Record<EstadoRebusquedaIntegral['fase'], string> = {
  INACTIVA: 'Sin pasadas',
  PREPARANDO: 'Leyendo el cubo y la lista de anticipos…',
  BUSCANDO: 'En curso',
  TERMINADA: 'Última pasada terminada',
  DETENIDA: 'Detenida',
  FALLIDA: 'Falló',
};

/** Muestra cómo se separan unas referencias y qué Integrales tendrían, sin escribir nada. */
function ProbarReferencias() {
  const [bl, setBl] = useState('');
  const [bk, setBk] = useState('');
  const [exportacion, setExportacion] = useState(false);
  const [prueba, setPrueba] = useState<PruebaIntegral | null>(null);
  const [probando, setProbando] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function probar(evento: React.FormEvent) {
    evento.preventDefault();
    setProbando(true);
    setError(null);
    try {
      const p = new URLSearchParams({ bl, bk, exportacion: String(exportacion) });
      setPrueba(await api.get<PruebaIntegral>(`/api/v1/admin/integral/probar?${p.toString()}`));
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo probar.');
    } finally {
      setProbando(false);
    }
  }

  return (
    <form className="probador-referencias" onSubmit={probar}>
      <h4>Probar referencias</h4>
      <p className="texto-ayuda">
        Pegue lo que hay en Referencia y REFERENCIA_BK de un anticipo para ver qué documentos se
        reconocen y qué Integral quedaría. No escribe nada.
      </p>
      <div className="rejilla-campos">
        <div className="campo campo-ancho">
          <label htmlFor="p-bl">Referencia (BL)</label>
          <input id="p-bl" value={bl} onChange={(e) => setBl(e.target.value)} maxLength={1000} />
        </div>
        <div className="campo campo-ancho">
          <label htmlFor="p-bk">REFERENCIA_BK</label>
          <input id="p-bk" value={bk} onChange={(e) => setBk(e.target.value)} maxLength={1000} />
        </div>
        <div className="campo">
          <label htmlFor="p-tipo">Tipo de operación</label>
          <select
            id="p-tipo"
            value={exportacion ? 'E' : 'I'}
            onChange={(e) => setExportacion(e.target.value === 'E')}
          >
            <option value="I">Importación / otro</option>
            <option value="E">Exportación</option>
          </select>
        </div>
      </div>
      <button
        type="submit"
        className="boton boton-secundario"
        disabled={probando || (bl.trim() === '' && bk.trim() === '')}
      >
        {probando ? 'Probando…' : 'Probar'}
      </button>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      {prueba && (
        <div className="resultado-prueba">
          <p>
            <strong>Integral resultante:</strong> {prueba.integral || 'ninguno'}
          </p>
          <p className="texto-ayuda">Documentos reconocidos, en el orden en que se buscan:</p>
          <ul className="chips-documentos">
            {prueba.segmentos.flatMap((s) =>
              s.documentos.map((d) => (
                <li key={d.referencia} className="chip">
                  {d.referencia}
                  {d.variantes.length > 1 && ` (también ${d.variantes.slice(1).join(', ')})`}
                </li>
              )),
            )}
            {prueba.segmentos.length === 0 && <li className="texto-ayuda">Ninguno</li>}
          </ul>
          {prueba.coincidencias.length > 0 && (
            <ul>
              {prueba.coincidencias.map((c) => (
                <li key={`${c.documento}-${c.buscado}`}>
                  {c.documento}
                  {c.buscado !== c.documento ? ` (como ${c.buscado})` : ''} → <strong>{c.integral}</strong>{' '}
                  · {c.hoja}
                </li>
              ))}
            </ul>
          )}
          {prueba.sinCoincidencia.length > 0 && (
            <p className="texto-ayuda">No están en el cubo: {prueba.sinCoincidencia.join(', ')}</p>
          )}
          <p className="texto-ayuda">Cubo leído: {formatearMomento(prueba.indiceCargadoEn)}</p>
        </div>
      )}
    </form>
  );
}

function formatearMomento(iso: string | null): string {
  if (!iso) return '—';
  const fecha = new Date(iso);
  if (Number.isNaN(fecha.getTime())) return '—';
  return fecha.toLocaleString('es-PE', {
    dateStyle: 'short',
    timeStyle: 'short',
    timeZone: 'America/Lima',
  });
}
