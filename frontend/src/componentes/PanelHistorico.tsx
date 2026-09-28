import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type {
  ContadoresMigracion,
  EstadoMigracion,
  LoteMigracion,
  PaginaEventosMigracion,
} from '../api/tipos';

/**
 * Migración de anticipos rendidos a Historico_Anticipos (docs/specs/migracion-historico.md).
 *
 * Fase 1: la simulación, que recorre lo pendiente sin escribir nada y deja un reporte. Los botones
 * del piloto y de la copia completa se muestran ya, desactivados, para que el recorrido completo
 * se vea desde el principio; se activan al aprobar cada fase.
 */
export function PanelHistorico() {
  const [estado, setEstado] = useState<EstadoMigracion | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pidiendo, setPidiendo] = useState(false);
  const [loteAbierto, setLoteAbierto] = useState<number | null>(null);

  const consultar = useCallback(async () => {
    try {
      setEstado(await api.get<EstadoMigracion>('/api/v1/admin/historico'));
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo consultar la migración.');
    }
  }, []);

  useEffect(() => {
    void consultar();
  }, [consultar]);

  const enCurso = estado?.progreso.enCurso ?? false;
  useEffect(() => {
    if (!enCurso) return;
    const reloj = setInterval(() => void consultar(), 3000);
    return () => clearInterval(reloj);
  }, [enCurso, consultar]);

  async function accion(ruta: string) {
    setPidiendo(true);
    setError(null);
    try {
      await api.post(ruta);
      await consultar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo completar la acción.');
    } finally {
      setPidiendo(false);
    }
  }

  const progreso = estado?.progreso;
  const prep = estado?.preparacion;
  const ultimaSimulacion = estado?.lotes.find((l) => l.tipo === 'SIMULACION' && l.estado !== 'EN_CURSO');
  const ultimoPiloto = estado?.lotes.find((l) => l.tipo === 'PILOTO');
  const ultimaCopia = estado?.lotes.find((l) => l.tipo === 'COMPLETA' || l.tipo === 'REINTENTO');

  return (
    <>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      <div className="tarjeta">
        <h3>Migración al histórico</h3>
        <p className="texto-ayuda">
          Mueve a <strong>Historico_Anticipos</strong> los anticipos en «Rendido a contabilidad»,
          «Anulado» y «Aplicado», con sus adjuntos y su historial de versiones. Primero se simula,
          después un lote piloto y, cuando esté aprobado, todo lo pendiente. «Migrar todo» también
          pone al día las copias cuyo origen cambió después de copiarlas.
        </p>

        {prep && (
          <p className={prep.lista ? 'texto-ayuda' : 'aviso aviso-bloqueo'}>
            {prep.error
              ? prep.error
              : prep.lista
                ? `Lista histórica preparada: columnas de trazabilidad creadas y hasta ${prep.limiteVersiones} versiones por elemento.`
                : `Falta preparar la lista histórica${
                    prep.columnasFaltantes.length > 0 ? ` (columnas: ${prep.columnasFaltantes.join(', ')})` : ''
                  }${prep.limiteVersiones < 500 ? ` · guarda solo ${prep.limiteVersiones} versiones` : ''}.`}
          </p>
        )}

        <div className="acciones-migracion">
          {enCurso ? (
            <button
              type="button"
              className="boton boton-secundario"
              disabled={pidiendo}
              onClick={() => void accion('/api/v1/admin/historico/detener')}
            >
              Detener
            </button>
          ) : (
            <button
              type="button"
              className="boton boton-primario"
              disabled={pidiendo || estado == null}
              onClick={() => void accion('/api/v1/admin/historico/simular')}
            >
              Simular migración
            </button>
          )}
          <button
            type="button"
            className="boton boton-secundario"
            disabled={pidiendo || enCurso || estado == null}
            onClick={() => {
              if (
                !confirm(
                  'Se copiarán 10 anticipos rendidos a Historico_Anticipos, con sus versiones y adjuntos. ' +
                    'La lista de trabajo no se toca. ¿Continuar?',
                )
              )
                return;
              void accion('/api/v1/admin/historico/piloto');
            }}
          >
            Migrar lote piloto
          </button>
          <button
            type="button"
            className="boton boton-secundario"
            disabled={pidiendo || enCurso || estado == null}
            onClick={() => {
              if (
                !confirm(
                  'Se copiarán a Historico_Anticipos todos los anticipos rendidos, anulados y aplicados que ' +
                    'queden pendientes, y se pondrán al día las copias desfasadas, ' +
                    'con sus versiones y adjuntos. Tarda unas 11 horas y se puede detener en cualquier ' +
                    'momento: al relanzarla retoma sin duplicar. La lista de trabajo no se toca. ¿Continuar?',
                )
              )
                return;
              void accion('/api/v1/admin/historico/migrar');
            }}
          >
            Migrar todo lo pendiente
          </button>
          <button
            type="button"
            className="boton boton-secundario"
            disabled={pidiendo || enCurso || estado == null}
            onClick={() => void accion('/api/v1/admin/historico/reintentar')}
            title="Vuelve sobre los anticipos que quedaron a medias o fallaron"
          >
            Reintentar fallidos
          </button>
        </div>
        <p className="texto-ayuda">
          La simulación no escribe nada en SharePoint. Lee la lista de trabajo, cuenta versiones y
          adjuntos de cada rendido y avisa de lo que daría problemas. Tarda varios minutos.
        </p>

        {progreso?.enCurso && (
          <div className="progreso-migracion">
            <p>
              <strong>
                {progreso.fase === 'LEYENDO_LISTAS'
                  ? 'Leyendo las listas…'
                  : progreso.fase === 'PREPARANDO'
                    ? 'Preparando la lista histórica…'
                    : progreso.fase === 'ESPERANDO_CONEXION'
                      ? `Sin conexión con Microsoft: esperando para reintentar (${progreso.procesados.toLocaleString('es-PE')} de ${progreso.total.toLocaleString('es-PE')})`
                      : `${progreso.fase === 'MIGRANDO' ? 'Migrando' : progreso.fase === 'RETIRANDO' ? 'Retirando del origen' : 'Revisando'} ${progreso.procesados.toLocaleString('es-PE')} de ${progreso.total.toLocaleString('es-PE')}`}
              </strong>
              {progreso.inicio ? ` · desde ${hora(progreso.inicio)}` : ''}
            </p>
            {progreso.total > 0 && (
              <progress max={progreso.total} value={progreso.procesados} aria-label="Progreso de la simulación" />
            )}
          </div>
        )}
      </div>

      <RetiroOrigen
        ocupado={pidiendo || enCurso || estado == null}
        ultimoRetiro={estado?.lotes.find((l) => l.tipo === 'RETIRO')}
        alLanzar={consultar}
        enCurso={enCurso}
      />

      {ultimaCopia?.contadores && (
        <ResumenCopia
          titulo={ETIQUETA_TIPO[ultimaCopia.tipo] ?? ultimaCopia.tipo}
          lote={ultimaCopia}
          c={ultimaCopia.contadores}
        />
      )}

      {ultimoPiloto?.contadores && <ResumenCopia titulo="Piloto" lote={ultimoPiloto} c={ultimoPiloto.contadores} />}

      {ultimaSimulacion?.contadores && <ResumenSimulacion lote={ultimaSimulacion} c={ultimaSimulacion.contadores} />}

      <div className="tarjeta">
        <h3>Lotes</h3>
        {estado && estado.lotes.length === 0 && <p className="texto-ayuda">Todavía no se ha ejecutado ninguno.</p>}
        {estado && estado.lotes.length > 0 && (
          <div className="contenedor-tabla">
            <table className="tabla-historial">
              <thead>
                <tr>
                  <th scope="col">Lote</th>
                  <th scope="col">Tipo</th>
                  <th scope="col">Estado</th>
                  <th scope="col">Inicio</th>
                  <th scope="col">Fin</th>
                  <th scope="col">Por</th>
                  <th scope="col" />
                </tr>
              </thead>
              <tbody>
                {estado.lotes.map((l) => (
                  <tr key={l.id} className={l.estado === 'FALLIDO' ? 'fila-atencion' : undefined}>
                    <td>#{l.id}</td>
                    <td>{ETIQUETA_TIPO[l.tipo] ?? l.tipo}</td>
                    <td>
                      <span className={`chip ${CLASE_ESTADO[l.estado] ?? ''}`}>{ETIQUETA_ESTADO[l.estado] ?? l.estado}</span>
                      {l.mensaje && <div className="texto-ayuda">{l.mensaje}</div>}
                    </td>
                    <td>{hora(l.inicio)}</td>
                    <td>{l.fin ? hora(l.fin) : '—'}</td>
                    <td className="celda-correo">{l.iniciadoPor}</td>
                    <td>
                      <button
                        type="button"
                        className="boton boton-texto"
                        onClick={() => setLoteAbierto((a) => (a === l.id ? null : l.id))}
                      >
                        {loteAbierto === l.id ? 'Cerrar' : 'Ver detalle'}
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {loteAbierto != null && <DetalleLote loteId={loteAbierto} />}
    </>
  );
}

function ResumenSimulacion({ lote, c }: { lote: LoteMigracion; c: ContadoresMigracion }) {
  const cifras: [string, string][] = [
    ['Pendientes de migrar', numero(c.pendientes)],
    ['Listos', numero(c.listos)],
    ['Con problemas', numero(c.conProblemas)],
    ['Ya en el histórico', numero(c.yaMigrados)],
    ['Adjuntos a copiar', numero(c.adjuntosTotal)],
    ['Versiones a reproducir', numero(c.versionesTotal)],
    [
      'Máximo de versiones',
      c.versionesMax == null
        ? '—'
        : `${numero(c.versionesMax)}${c.anticipoVersionesMax ? ` (anticipo ${c.anticipoVersionesMax})` : ''}`,
    ],
    ['Con expediente abierto', numero(c.expedientesAbiertos)],
  ];
  return (
    <div className="tarjeta">
      <h3>
        Última simulación · lote #{lote.id}
        {lote.estado !== 'TERMINADO' && ` (${ETIQUETA_ESTADO[lote.estado] ?? lote.estado})`}
      </h3>
      <dl className="cifras-migracion">
        {cifras.map(([etiqueta, valor]) => (
          <div key={etiqueta}>
            <dt>{etiqueta}</dt>
            <dd>{valor}</dd>
          </div>
        ))}
      </dl>
      {c.horasEstimadas != null && (
        <p className="texto-ayuda">
          Duración estimada de la copia completa: <strong>≈ {c.horasEstimadas.toLocaleString('es-PE')} h</strong>{' '}
          (con {numero(c.msPorLectura)} ms por consulta medidos ahora; el piloto dará la cifra real).
        </p>
      )}
    </div>
  );
}

function ResumenCopia({ titulo, lote, c }: { titulo: string; lote: LoteMigracion; c: ContadoresMigracion }) {
  const cifras: [string, string][] = [
    ['Migrados', numero(c.MIGRADO ?? 0)],
    ['Migrados con incidencias', numero(c.MIGRADO_CON_INCIDENCIAS ?? 0)],
    ['Con error', numero(c.ERROR ?? 0)],
    ['Omitidos', numero((c.OMITIDO ?? 0) + (c.YA_MIGRADO ?? 0))],
    ['Versiones copiadas', numero(c.versionesCopiadas)],
    ['Adjuntos copiados', numero(c.adjuntosCopiados)],
    ['Segundos por anticipo', numero(c.segundosPorAnticipo)],
  ];
  return (
    <div className="tarjeta">
      <h3>
        {titulo} · lote #{lote.id} · {ETIQUETA_ESTADO[lote.estado] ?? lote.estado}
      </h3>
      <dl className="cifras-migracion">
        {cifras.map(([etiqueta, valor]) => (
          <div key={etiqueta}>
            <dt>{etiqueta}</dt>
            <dd>{valor}</dd>
          </div>
        ))}
      </dl>
      {c.horasEstimadasTotal != null && (
        <p className="texto-ayuda">
          Con los tiempos medidos en el piloto ({numero(c.msPorLlamada)} ms por llamada), la copia completa
          llevaría <strong>≈ {c.horasEstimadasTotal.toLocaleString('es-PE')} h</strong>.
        </p>
      )}
      <p className="texto-ayuda">
        Revise cada anticipo en SharePoint con su «ID en histórico»: campos, adjuntos e historial de versiones
        deben coincidir con el original.
      </p>
    </div>
  );
}

function DetalleLote({ loteId }: { loteId: number }) {
  const [filtro, setFiltro] = useState('');
  const [pagina, setPagina] = useState(0);
  const [datos, setDatos] = useState<PaginaEventosMigracion | null>(null);
  const [error, setError] = useState<string | null>(null);
  const TAMANO = 50;

  useEffect(() => {
    const control = new AbortController();
    const p = new URLSearchParams({ resultado: filtro, pagina: String(pagina), tamano: String(TAMANO) });
    api
      .get<PaginaEventosMigracion>(`/api/v1/admin/historico/lotes/${loteId}/eventos?${p.toString()}`, control.signal)
      .then((d) => {
        setDatos(d);
        setError(null);
      })
      .catch((e) => {
        if ((e as Error).name === 'AbortError') return;
        setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar el detalle.');
      });
    return () => control.abort();
  }, [loteId, filtro, pagina]);

  async function descargarCsv() {
    try {
      const blob = await api.descargar(`/api/v1/admin/historico/lotes/${loteId}/reporte.csv`);
      const url = URL.createObjectURL(blob);
      const enlace = document.createElement('a');
      enlace.href = url;
      enlace.download = `migracion-lote-${loteId}.csv`;
      enlace.click();
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo descargar el reporte.');
    }
  }

  const ultima = datos ? Math.max(Math.ceil(datos.total / TAMANO) - 1, 0) : 0;

  return (
    <div className="tarjeta">
      <div className="barra-acciones">
        <h3>Detalle del lote #{loteId}</h3>
        <button type="button" className="boton boton-secundario" onClick={() => void descargarCsv()}>
          Descargar CSV
        </button>
      </div>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {datos && (
        <div className="acciones-migracion">
          <select
            id={`filtro-lote-${loteId}`}
            aria-label="Filtrar por resultado"
            value={filtro}
            onChange={(e) => {
              setFiltro(e.target.value);
              setPagina(0);
            }}
          >
            <option value="">Todos ({numero(Object.values(datos.porResultado).reduce((a, b) => a + b, 0))})</option>
            {Object.entries(datos.porResultado).map(([r, n]) => (
              <option key={r} value={r}>
                {ETIQUETA_RESULTADO[r] ?? r} ({numero(n)})
              </option>
            ))}
          </select>
        </div>
      )}
      {datos && (
        <div className="contenedor-tabla">
          <table className="tabla-historial">
            <thead>
              <tr>
                <th scope="col">Anticipo</th>
                <th scope="col">Código</th>
                <th scope="col">Resultado</th>
                <th scope="col">ID en histórico</th>
                <th scope="col" className="celda-importe">Versiones</th>
                <th scope="col" className="celda-importe">Adjuntos</th>
                <th scope="col">Problemas y avisos</th>
              </tr>
            </thead>
            <tbody>
              {datos.items.map((ev) => (
                <tr key={ev.origenSpId} className={ev.resultado === 'CON_PROBLEMAS' ? 'fila-atencion' : undefined}>
                  <td>{ev.origenSpId}</td>
                  <td>{ev.detalle?.codigo ?? '—'}</td>
                  <td>{ETIQUETA_RESULTADO[ev.resultado] ?? ev.resultado}</td>
                  <td>{ev.detalle?.historicoId ?? '—'}</td>
                  <td className="celda-importe">{copiadas(ev.detalle?.versionesCopiadas, ev.detalle?.versiones)}</td>
                  <td className="celda-importe">{copiadas(ev.detalle?.adjuntosCopiados, ev.detalle?.adjuntos)}</td>
                  <td className="celda-detalle">
                    {(ev.detalle?.problemas ?? []).map((p) => (
                      <div key={p}>{p}</div>
                    ))}
                    {(ev.detalle?.avisos ?? []).map((a) => (
                      <div key={a} className="texto-ayuda">
                        {a}
                      </div>
                    ))}
                  </td>
                </tr>
              ))}
              {datos.items.length === 0 && (
                <tr>
                  <td colSpan={7} className="sin-resultados">
                    Sin elementos con ese resultado.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      )}
      {datos && ultima > 0 && (
        <div className="acciones-migracion">
          <button type="button" className="boton boton-texto" disabled={pagina === 0} onClick={() => setPagina((p) => p - 1)}>
            Anterior
          </button>
          <span className="texto-ayuda">
            Página {pagina + 1} de {ultima + 1}
          </span>
          <button
            type="button"
            className="boton boton-texto"
            disabled={pagina >= ultima}
            onClick={() => setPagina((p) => p + 1)}
          >
            Siguiente
          </button>
        </div>
      )}
    </div>
  );
}

const ETIQUETA_TIPO: Record<string, string> = {
  SIMULACION: 'Simulación',
  PILOTO: 'Piloto',
  COMPLETA: 'Copia completa',
  REINTENTO: 'Reintento',
  NOCTURNA: 'Nocturna',
  RETIRO: 'Retiro del origen',
};

const ETIQUETA_ESTADO: Record<string, string> = {
  EN_CURSO: 'En curso',
  TERMINADO: 'Terminado',
  DETENIDO: 'Detenido',
  FALLIDO: 'Falló',
};

const CLASE_ESTADO: Record<string, string> = {
  EN_CURSO: 'chip-pendiente',
  TERMINADO: 'chip-ok',
  DETENIDO: 'chip-pendiente',
  FALLIDO: 'chip-anulado',
};

const ETIQUETA_RESULTADO: Record<string, string> = {
  LISTO: 'Listo para migrar',
  CON_PROBLEMAS: 'Con problemas',
  YA_MIGRADO: 'Ya en el histórico',
  MIGRADO: 'Migrado',
  MIGRADO_CON_INCIDENCIAS: 'Migrado con incidencias',
  ERROR: 'Error',
  OMITIDO: 'Omitido',
};

function numero(n: number | null | undefined): string {
  return n == null ? '—' : n.toLocaleString('es-PE');
}

/** «12 / 12» cuando ya se copiaron; solo el total en una simulación. */
function copiadas(hechas: number | null | undefined, total: number | null | undefined): string {
  return hechas == null ? numero(total) : `${numero(hechas)} / ${numero(total)}`;
}

function hora(iso: string | null | undefined): string {
  if (!iso) return '—';
  const f = new Date(iso);
  if (Number.isNaN(f.getTime())) return '—';
  return f.toLocaleString('es-PE', { dateStyle: 'short', timeStyle: 'short', timeZone: 'America/Lima' });
}

/**
 * Retiro del origen (fase 7): lo verificado pasa a la papelera de reciclaje del sitio, recuperable
 * 93 días. Es lo único de toda la migración que quita algo de la lista de trabajo, así que pide
 * escribir RETIRAR. En PayControl nada desaparece: el anticipo queda archivado, con su expediente
 * y sus documentos, que pasan a leerse del histórico.
 */
function RetiroOrigen({
  ocupado,
  ultimoRetiro,
  alLanzar,
  enCurso,
}: {
  ocupado: boolean;
  ultimoRetiro?: LoteMigracion;
  alLanzar: () => Promise<void>;
  enCurso: boolean;
}) {
  const [cuentas, setCuentas] = useState<{ listos: number; desfase: number; retirados: number; sinCopiar: number } | null>(
    null,
  );
  const [texto, setTexto] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [pidiendo, setPidiendo] = useState(false);

  const cargar = useCallback(async () => {
    try {
      setCuentas(await api.get('/api/v1/admin/historico/retiro'));
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo consultar el retiro.');
    }
  }, []);

  useEffect(() => {
    if (!enCurso) void cargar();
  }, [enCurso, cargar]);

  async function retirar() {
    setPidiendo(true);
    setError(null);
    try {
      await api.post('/api/v1/admin/historico/retirar', { confirmacion: texto.trim() });
      setTexto('');
      await alLanzar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo iniciar el retiro.');
    } finally {
      setPidiendo(false);
    }
  }

  const c = (ultimoRetiro?.contadores ?? null) as unknown as Record<string, unknown> | null;
  const n = (clave: string) => Number((c as Record<string, unknown> | null)?.[clave] ?? 0);

  return (
    <div className="tarjeta">
      <h3>Retirar del origen</h3>
      <p className="texto-ayuda">
        Envía a la <strong>papelera de reciclaje</strong> del sitio (recuperable durante 93 días) lo
        que ya está copiado y verificado. Antes de retirar cada uno se comprueba contra SharePoint que
        la copia es suya, que el origen no cambió desde que se copió y que todos sus adjuntos están en
        el histórico. En PayControl nada desaparece: queda archivado, con su expediente y sus
        documentos.
      </p>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {cuentas && (
        <dl className="detalle-anticipo">
          <div>
            <dt>Copiados y listos para revisar al retirar</dt>
            <dd>{cuentas.listos.toLocaleString('es-PE')}</dd>
          </div>
          <div>
            <dt>De ellos, tocados en el origen tras copiarse</dt>
            <dd>{cuentas.desfase.toLocaleString('es-PE')}</dd>
          </div>
          <div>
            <dt>Aún sin copiar</dt>
            <dd>{cuentas.sinCopiar.toLocaleString('es-PE')}</dd>
          </div>
          <div>
            <dt>Ya retirados</dt>
            <dd>{cuentas.retirados.toLocaleString('es-PE')}</dd>
          </div>
        </dl>
      )}
      {cuentas && (cuentas.desfase > 0 || cuentas.sinCopiar > 0) && (
        <p className="aviso aviso-info">
          Un flujo diario de Power Automate modifica cada tarde anticipos ya cerrados sin cambiar ningún
          dato. Esos se retiran igual: al retirar se compara el contenido, y solo se detiene el que de
          verdad cambió, que «Migrar todo lo pendiente» pone al día. Los aún sin copiar esperan a esa copia.
        </p>
      )}
      <div className="campo confirmar-retiro">
        <label htmlFor="confirmar-retiro">
          Para retirar {cuentas ? cuentas.listos.toLocaleString('es-PE') : ''} anticipos del origen, escriba RETIRAR
        </label>
        <input
          id="confirmar-retiro"
          value={texto}
          autoComplete="off"
          disabled={ocupado || pidiendo}
          onChange={(e) => setTexto(e.target.value)}
        />
      </div>
      <div className="acciones-migracion">
        <button
          type="button"
          className="boton boton-peligro-solido"
          disabled={ocupado || pidiendo || texto.trim() !== 'RETIRAR' || !cuentas || cuentas.listos === 0}
          onClick={() => void retirar()}
        >
          {pidiendo ? 'Iniciando…' : 'Retirar del origen lo verificado'}
        </button>
      </div>
      {c && (
        <p className="texto-ayuda">
          Último retiro (lote #{ultimoRetiro?.id}, {ultimoRetiro?.estado.toLowerCase()}): {n('RETIRADO')} retirados,{' '}
          {n('DESFASE')} desfasados, {n('NO_RETIRADO')} no retirados por alguna diferencia y {n('ERROR')} con error.
          El detalle de cada uno está en la lista de lotes.
        </p>
      )}
    </div>
  );
}
