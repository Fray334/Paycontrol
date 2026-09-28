import { useEffect, useMemo, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { FilaHistorial, PaginaHistorial } from '../api/tipos';
import { esObservado, etiquetaEstado } from '../api/expediente';
import { useSesion } from '../auth/SesionContexto';
import { Desplegable } from '../componentes/Desplegable';
import { RendirFactura } from '../componentes/RendirFactura';
import { DeshacerAnulacion, GestionAnticipo } from '../componentes/GestionAnticipo';
import { EnviarACostos } from '../componentes/EnviarACostos';
import { CerrarSaldo } from '../componentes/CerrarSaldo';
import { CorregirAnticipo, ResponderObservacion } from '../componentes/CorregirAnticipo';
import { DocumentosAnticipo } from '../componentes/DocumentosAnticipo';
import { HistorialExpediente } from '../componentes/HistorialExpediente';

/**
 * Historial de anticipos con filtros, orden y paginacion.
 *
 * Todo el trabajo ocurre en el servidor: cada cambio de filtro es una consulta nueva. La
 * Power App hacia lo contrario, traerse las filas y filtrarlas en el cliente, y por eso
 * cambiaba de comportamiento al pasar de 2 000 registros. Con 3 767 anticipos en la lista,
 * filtrar aqui significaria mostrar resultados incompletos sin decirlo.
 *
 * El alcance lo decide el backend, no esta pantalla: el conmutador de historial general solo
 * se ofrece a quien tiene rol de administrador, y aun asi la respuesta declara en
 * `alcanceGlobal` que alcance se aplico de verdad.
 */

const TAMANO = 25;

interface FiltrosUi {
  q: string;
  estado: string;
  tipoOperacion: string;
  sede: string;
  area: string;
  solicitante: string;
  situacion: string;
  fechaDesde: string;
  fechaHasta: string;
}

const FILTROS_VACIOS: FiltrosUi = {
  q: '',
  estado: '',
  tipoOperacion: '',
  sede: '',
  area: '',
  solicitante: '',
  situacion: '',
  fechaDesde: '',
  fechaHasta: '',
};

interface Opciones {
  estados: string[];
  tiposOperacion: string[];
  sedes: string[];
  areas: string[];
  solicitantes: string[];
}

/** Columnas por las que el backend admite ordenar. Debe coincidir con su lista blanca. */
const COLUMNAS = [
  { clave: 'codigo', etiqueta: 'Código' },
  { clave: 'fecha', etiqueta: 'Fecha' },
  { clave: 'razonSocial', etiqueta: 'Beneficiario' },
  { clave: 'importe', etiqueta: 'Importe' },
  { clave: 'estado', etiqueta: 'Estado' },
] as const;

export function Historial({ alVolver }: { alVolver: () => void }) {
  const { perfil } = useSesion();

  const [filtros, setFiltros] = useState<FiltrosUi>(FILTROS_VACIOS);
  // El texto libre se aplica con retardo: escribir 'MAERSK' son seis consultas si cada
  // pulsacion dispara una, y solo la ultima interesa.
  const [qAplicado, setQAplicado] = useState('');
  const [ordenarPor, setOrdenarPor] = useState<string>('fecha');
  const [direccion, setDireccion] = useState<'asc' | 'desc'>('desc');
  const [pagina, setPagina] = useState(0);
  const [global, setGlobal] = useState(false);

  const [datos, setDatos] = useState<PaginaHistorial | null>(null);
  const [opciones, setOpciones] = useState<Opciones | null>(null);
  const [cargando, setCargando] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [expandida, setExpandida] = useState<number | null>(null);

  function cambiar<C extends keyof FiltrosUi>(campo: C, valor: FiltrosUi[C]) {
    setFiltros((f) => ({ ...f, [campo]: valor }));
    // Cambiar un filtro estando en la pagina 4 dejaria una tabla vacia sin explicacion.
    if (campo !== 'q') {
      setPagina(0);
    }
  }

  useEffect(() => {
    const temporizador = setTimeout(() => {
      setQAplicado(filtros.q.trim());
      setPagina(0);
    }, 350);
    return () => clearTimeout(temporizador);
  }, [filtros.q]);

  useEffect(() => {
    const control = new AbortController();
    api
      .get<Opciones>(`/api/v1/historial/opciones${global ? '?global=true' : ''}`, control.signal)
      .then(setOpciones)
      .catch(() => setOpciones(null));
    return () => control.abort();
  }, [global]);

  const consulta = useMemo(() => {
    const p = new URLSearchParams();
    if (qAplicado) p.set('q', qAplicado);
    if (filtros.estado) p.set('estado', filtros.estado);
    if (filtros.tipoOperacion) p.set('tipoOperacion', filtros.tipoOperacion);
    if (filtros.sede) p.set('sede', filtros.sede);
    if (filtros.area) p.set('area', filtros.area);
    if (filtros.solicitante) p.set('solicitante', filtros.solicitante);
    if (filtros.situacion) p.set('situacion', filtros.situacion);
    if (filtros.fechaDesde) p.set('fechaDesde', inicioDelDia(filtros.fechaDesde));
    if (filtros.fechaHasta) p.set('fechaHasta', finDelDia(filtros.fechaHasta));
    p.set('ordenarPor', ordenarPor);
    p.set('direccion', direccion);
    p.set('pagina', String(pagina));
    p.set('tamano', String(TAMANO));
    if (global) p.set('global', 'true');
    return p.toString();
  }, [qAplicado, filtros, ordenarPor, direccion, pagina, global]);

  // Se incrementa tras rendir una factura para releer la pagina: la fila cambia de estado y
  // pierde el boton, y dejarla como estaba invita a subir la misma factura dos veces.
  const [refresco, setRefresco] = useState(0);

  useEffect(() => {
    const control = new AbortController();
    setCargando(true);
    api
      .get<PaginaHistorial>(`/api/v1/historial?${consulta}`, control.signal)
      .then((p) => {
        // Los segundos para deshacer se convierten en una hora fija al llegar: contados desde el
        // montaje del aviso, volvían a empezar cada vez que se cerraba y reabría el detalle.
        const ahora = Date.now();
        setDatos({
          ...p,
          filas: p.filas.map((f) => ({
            ...f,
            deshacerAnulacionHasta:
              f.segundosParaDeshacerAnulacion > 0 ? ahora + f.segundosParaDeshacerAnulacion * 1000 : 0,
          })),
        });
        setError(null);
      })
      .catch((e) => {
        if ((e as Error).name === 'AbortError') return;
        setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar el historial.');
      })
      .finally(() => {
        // Una peticion abortada ya fue reemplazada por otra que sigue en curso: apagar el
        // indicador aqui haria parpadear la tabla en cada pulsacion.
        if (!control.signal.aborted) setCargando(false);
      });
    return () => control.abort();
  }, [consulta, refresco]);

  function ordenarPorColumna(clave: string) {
    if (ordenarPor === clave) {
      setDireccion((d) => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setOrdenarPor(clave);
      setDireccion('desc');
    }
    setPagina(0);
  }

  const hayFiltros =
    qAplicado !== '' || Object.entries(filtros).some(([c, v]) => c !== 'q' && v !== '');

  const total = datos?.total ?? 0;
  const ultimaPagina = Math.max(Math.ceil(total / TAMANO) - 1, 0);
  const desde = total === 0 ? 0 : pagina * TAMANO + 1;
  const hasta = Math.min((pagina + 1) * TAMANO, total);

  return (
    <div className="historial">
      <div className="cabecera-formulario">
        <div>
          <h2>Historial de anticipos</h2>
          <p className="texto-ayuda">
            {datos?.alcanceGlobal
              ? 'Mostrando los anticipos de toda la organización.'
              : 'Mostrando sus anticipos y los registrados a su nombre.'}
          </p>
        </div>
        <button type="button" className="boton boton-texto" onClick={alVolver}>
          Volver
        </button>
      </div>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      <div className="panel-filtros">
        <div className="rejilla-filtros">
          <div className="campo campo-ancho">
            <label htmlFor="h-q">Buscar</label>
            <input
              id="h-q"
              type="search"
              value={filtros.q}
              onChange={(e) => cambiar('q', e.target.value)}
              placeholder="Código o número, beneficiario, RUC, BL/BK, Integral, cliente, factura, solicitante…"
            />
          </div>

          <Desplegable
            id="h-estado"
            etiqueta="Estado"
            valor={filtros.estado}
            opciones={opciones?.estados}
            alCambiar={(v) => cambiar('estado', v)}
          />
          <Desplegable
            id="h-tipo"
            etiqueta="Tipo de operación"
            valor={filtros.tipoOperacion}
            opciones={opciones?.tiposOperacion}
            alCambiar={(v) => cambiar('tipoOperacion', v)}
          />
          <Desplegable
            id="h-sede"
            etiqueta="Sede"
            valor={filtros.sede}
            opciones={opciones?.sedes}
            alCambiar={(v) => cambiar('sede', v)}
          />
          <Desplegable
            id="h-area"
            etiqueta="Área"
            valor={filtros.area}
            opciones={opciones?.areas}
            alCambiar={(v) => cambiar('area', v)}
          />
          {datos?.alcanceGlobal && (
            <Desplegable
              id="h-solicitante"
              etiqueta="Solicitante"
              valor={filtros.solicitante}
              opciones={opciones?.solicitantes}
              alCambiar={(v) => cambiar('solicitante', v)}
            />
          )}

          <div className="campo">
            <label htmlFor="h-situacion">Rendición</label>
            <select
              id="h-situacion"
              value={filtros.situacion}
              onChange={(e) => cambiar('situacion', e.target.value)}
            >
              <option value="">Todas</option>
              <option value="PENDIENTE_FACTURA">Pendiente de factura</option>
              <option value="PAGO_POR_CONFIRMAR">Pago por confirmar</option>
              <option value="EN_VALIDACION">Enviado a costos</option>
              <option value="CERRADO">Cerrado</option>
              <option value="EN_APROBACION">En aprobación</option>
              <option value="APROBADO">Listo para contabilidad</option>
              <option value="RECHAZADO">Rechazado</option>
              <option value="ANULADO">Anulado</option>
            </select>
          </div>

          <div className="campo">
            <label htmlFor="h-desde">Desde</label>
            <input
              id="h-desde"
              type="date"
              value={filtros.fechaDesde}
              max={filtros.fechaHasta || undefined}
              onChange={(e) => cambiar('fechaDesde', e.target.value)}
            />
          </div>
          <div className="campo">
            <label htmlFor="h-hasta">Hasta</label>
            <input
              id="h-hasta"
              type="date"
              value={filtros.fechaHasta}
              min={filtros.fechaDesde || undefined}
              onChange={(e) => cambiar('fechaHasta', e.target.value)}
            />
          </div>
        </div>

        <div className="pie-filtros">
          {perfil?.esAdmin && (
            <label className="casilla">
              <input
                type="checkbox"
                checked={global}
                onChange={(e) => {
                  setGlobal(e.target.checked);
                  cambiar('solicitante', '');
                }}
              />
              Ver historial de toda la organización
            </label>
          )}

          <span className="resumen-total">
            {cargando && !datos
              ? 'Cargando…'
              : total === 0
                ? 'Sin resultados'
                : `${desde}–${hasta} de ${total.toLocaleString('es-PE')}`}
          </span>

          {hayFiltros && (
            <button
              type="button"
              className="boton boton-texto"
              onClick={() => {
                setFiltros(FILTROS_VACIOS);
                setQAplicado('');
                setPagina(0);
              }}
            >
              Limpiar filtros
            </button>
          )}
        </div>
      </div>

      <div className={`contenedor-tabla${cargando ? ' cargando-datos' : ''}`}>
        <table className="tabla-historial">
          <thead>
            <tr>
              {COLUMNAS.map((c) => (
                // aria-sort va en la celda de cabecera, no en el boton: describe el estado
                // de la columna, no el control que lo cambia.
                <th
                  key={c.clave}
                  scope="col"
                  aria-sort={
                    ordenarPor === c.clave
                      ? direccion === 'asc'
                        ? 'ascending'
                        : 'descending'
                      : 'none'
                  }
                >
                  <button
                    type="button"
                    className="boton-orden"
                    onClick={() => ordenarPorColumna(c.clave)}
                  >
                    {c.etiqueta}
                    <span aria-hidden="true">
                      {ordenarPor === c.clave ? (direccion === 'asc' ? ' ▲' : ' ▼') : ''}
                    </span>
                  </button>
                </th>
              ))}
              <th scope="col">Rendición</th>
            </tr>
          </thead>
          <tbody>
            {datos?.filas.length === 0 && (
              <tr>
                <td colSpan={6} className="sin-resultados">
                  {hayFiltros
                    ? 'Ningún anticipo coincide con los filtros aplicados.'
                    : 'Todavía no hay anticipos registrados.'}
                </td>
              </tr>
            )}

            {datos?.filas.map((f) => (
              <FilaAnticipo
                key={f.id}
                fila={f}
                abierta={expandida === f.id}
                alAlternar={() => setExpandida((a) => (a === f.id ? null : f.id))}
                alRendir={() => setRefresco((n) => n + 1)}
              />
            ))}
          </tbody>
        </table>
      </div>

      {total > TAMANO && (
        <div className="paginacion">
          <button
            type="button"
            className="boton boton-secundario"
            disabled={pagina === 0 || cargando}
            onClick={() => setPagina((p) => Math.max(p - 1, 0))}
          >
            Anterior
          </button>
          <span>
            Página {pagina + 1} de {ultimaPagina + 1}
          </span>
          <button
            type="button"
            className="boton boton-secundario"
            disabled={pagina >= ultimaPagina || cargando}
            onClick={() => setPagina((p) => Math.min(p + 1, ultimaPagina))}
          >
            Siguiente
          </button>
        </div>
      )}
    </div>
  );
}

function FilaAnticipo({
  fila,
  abierta,
  alAlternar,
  alRendir,
}: {
  fila: FilaHistorial;
  abierta: boolean;
  alAlternar: () => void;
  alRendir: () => void;
}) {
  const devueltoPorCostos = fila.estadoExpediente === 'OBSERVADO_POR_COSTOS';
  const [rindiendo, setRindiendo] = useState(false);
  // El panel de rendir se cierra al terminar; sin esto su mensaje —el estado en que quedó y, en
  // FFWD, si el correo llegó a Contabilidad— se perdía con él.
  const [resultado, setResultado] = useState<string | null>(null);
  // Un anticipo devuelto por Costos admite tres salidas; solo una puede estar abierta a la vez.
  const [panel, setPanel] = useState<'corregir' | 'responder' | 'anular' | 'reasignar' | 'enviar' | 'saldo' | null>(
    null,
  );
  // La lista de documentos se carga al montarse. Sin este contador, la factura recien
  // adjuntada no aparecia hasta cerrar el detalle y volver a abrirlo.
  const [refrescoDocs, setRefrescoDocs] = useState(0);
  return (
    <>
      <tr className={abierta ? 'fila-abierta' : undefined}>
        <td>
          <button
            type="button"
            className="boton-detalle"
            onClick={alAlternar}
            aria-expanded={abierta}
          >
            <span aria-hidden="true">{abierta ? '▾' : '▸'}</span>{' '}
            {fila.codigoAnticipo ?? `#${fila.id}`}
          </button>
        </td>
        <td>{formatearFecha(fila.fecha)}</td>
        <td className="celda-beneficiario">{fila.razonSocial ?? '—'}</td>
        <td className="celda-importe">{formatearImporte(fila.moneda, fila.importe)}</td>
        <td>
          {/* SharePoint dice «Enviado a costos» durante todo el recorrido: aquí no hay motivo
              para repetir esa simplificación, porque el estado interno sí sabe si está en Mesa
              de Partes, en Contabilidad o devuelto para subsanar. Se muestra el fiel cuando
              existe, y el de SharePoint mientras el expediente aún no ha nacido. */}
          <span
            className={`chip ${claseEstado(fila.estado)}${
              esObservado(fila.estadoExpediente) ? ' chip-pendiente' : ''
            }`}
          >
            {etiquetaEstado(fila.estadoExpediente) ?? fila.estado ?? '—'}
          </span>
        </td>
        <td>
          {/* La situación, no la bandera factura_subida: 365 anticipos ya rendidos la tienen en
              false porque su factura se gestionó fuera de la aplicación, y aquí salían como «No». */}
          <span
            className={`chip ${CLASE_SITUACION[fila.situacion ?? ''] ?? ''}`}
            title={fila.situacion === 'APROBADO' ? 'Aprobado; falta que un administrador genere el PDF y lo envíe a contabilidad' : undefined}
          >
            {ETIQUETA_SITUACION[fila.situacion ?? ''] ?? '—'}
          </span>
        </td>
      </tr>

      {abierta && (
        <tr className="fila-detalle">
          <td colSpan={6}>
            <dl className="detalle-anticipo">
              <Dato etiqueta="Solicitante" valor={fila.solicitante} />
              <Dato etiqueta="Registrado por" valor={fila.emailUsuario} />
              <Dato etiqueta="RUC" valor={fila.rucBeneficiario} />
              <Dato etiqueta="Concepto" valor={fila.concepto} />
              <Dato etiqueta="Tipo de anticipo" valor={fila.tipoAnticipo ?? 'Pago por anticipo'} />
              {fila.infoParticion && <Dato etiqueta="Partición" valor={fila.infoParticion} />}
              {fila.enHistorico && (
                <Dato etiqueta="Ubicación" valor="Histórico (retirado de la lista de trabajo)" />
              )}
              <Dato etiqueta="Área" valor={juntar(fila.areaGeneral, fila.area)} />
              <Dato etiqueta="Sede" valor={fila.sede} />
              <Dato etiqueta="Tipo de operación" valor={fila.tipoOperacion} />
              <Dato etiqueta="BL" valor={fila.referenciaBl} />
              <Dato etiqueta="BK" valor={fila.referenciaBk} />
              <Dato etiqueta="Cliente" valor={fila.cliente} />
              <Dato etiqueta="Integral" valor={fila.integral} />
              <Dato etiqueta="Aprobación" valor={fila.statusAprob} />
              <Dato etiqueta="Nº de factura" valor={fila.nFactura} />
              <Dato etiqueta="Adjuntos" valor={fila.adjuntos > 0 ? String(fila.adjuntos) : null} />
              <Dato etiqueta="Nº de registro" valor={String(fila.id)} />
              {fila.observaciones && (
                <div className="dato-ancho">
                  <dt>Observaciones</dt>
                  <dd>{fila.observaciones}</dd>
                </div>
              )}
            </dl>

            <DocumentosAnticipo anticipoId={fila.id} refresco={refrescoDocs} />

            {/* El recorrido por las areas, con las observaciones que haya que subsanar. */}
            <HistorialExpediente anticipoId={fila.id} />

            {/* `puedeSubirFactura` lo decide el servidor: quien lo registró, el ejecutivo a
                cuyo nombre se pidió, o un administrador. No se deduce aquí. */}
            {fila.puedeConfirmarPago && !rindiendo && panel == null && (
              <ConfirmarPago fila={fila} alConfirmar={alRendir} />
            )}

            {/* Anticipo directo con el PDF de contabilidad: la factura ya está, falta mandarlo. */}
            {fila.puedeEnviarACostos && !rindiendo && panel == null && (
              <div className="acciones">
                <button type="button" className="boton boton-primario" onClick={() => setPanel('enviar')}>
                  Enviar a Costos
                </button>
              </div>
            )}
            {panel === 'enviar' && (
              <EnviarACostos
                fila={fila}
                alTerminar={(mensaje) => {
                  setResultado(mensaje ?? null);
                  setPanel(null);
                  setRefrescoDocs((n) => n + 1);
                  alRendir();
                }}
                alCancelar={() => setPanel(null)}
              />
            )}

            {fila.puedeSubirFactura && !rindiendo && panel == null && (
              <div className="acciones">
                <button
                  type="button"
                  className="boton boton-primario"
                  onClick={() => {
                    setResultado(null);
                    setRindiendo(true);
                  }}
                >
                  {devueltoPorCostos
                    ? 'Volver a rendir'
                    : fila.facturaSubida
                      ? 'Rendir de nuevo'
                      : 'Rendir factura'}
                </button>
                {/* Solo cuando Costos lo devolvió: en el resto del recorrido el dato ya se dio
                    por bueno y el expediente no está en manos de quien rinde. */}
                {devueltoPorCostos && (
                  <>
                    <button
                      type="button"
                      className="boton boton-secundario"
                      onClick={() => setPanel('corregir')}
                    >
                      Corregir datos
                    </button>
                    <button
                      type="button"
                      className="boton boton-texto"
                      onClick={() => setPanel('responder')}
                    >
                      Responder sin factura
                    </button>
                  </>
                )}
              </div>
            )}

            {panel === 'corregir' && (
              <CorregirAnticipo
                fila={fila}
                alTerminar={() => {
                  setPanel(null);
                  alRendir();
                }}
                alCancelar={() => setPanel(null)}
              />
            )}

            {panel === 'responder' && (
              <ResponderObservacion
                fila={fila}
                alTerminar={() => {
                  setPanel(null);
                  alRendir();
                }}
                alCancelar={() => setPanel(null)}
              />
            )}
            {fila.facturaSubida && (
              <p className="texto-ayuda">
                Ya rendido{fila.nFactura ? ` con la factura ${fila.nFactura}` : ''}.
              </p>
            )}
            {resultado && !rindiendo && (
              <p className="aviso aviso-ok" role="status">
                {resultado}
              </p>
            )}
            {(fila.deshacerAnulacionHasta ?? 0) > Date.now() && (
              <DeshacerAnulacion fila={fila} alTerminar={alRendir} />
            )}

            {/* Administrador general o del área. Aparte y al final: son decisiones sobre el
                anticipo de otro, no parte del flujo de quien rinde. */}
            {fila.puedeGestionar && !rindiendo && panel == null
              && fila.estado !== 'Anulado' && fila.situacion !== 'CERRADO' && (
              <div className="acciones acciones-gestion">
                <button type="button" className="boton boton-secundario" onClick={() => setPanel('reasignar')}>
                  Reasignar ejecutivo
                </button>
                <button type="button" className="boton boton-texto peligro" onClick={() => setPanel('anular')}>
                  Anular anticipo
                </button>
              </div>
            )}
            {(panel === 'anular' || panel === 'reasignar') && (
              <GestionAnticipo
                fila={fila}
                modo={panel}
                alTerminar={() => {
                  setPanel(null);
                  alRendir();
                }}
                alCancelar={() => setPanel(null)}
              />
            )}

            {/* Saldo de una partición: se puede cerrar sin factura. Nunca un original. */}
            {fila.puedeCerrarSaldo && !rindiendo && panel == null && (
              <div className="acciones">
                <button type="button" className="boton boton-secundario" onClick={() => setPanel('saldo')}>
                  Cerrar saldo sin factura
                </button>
              </div>
            )}
            {panel === 'saldo' && (
              <CerrarSaldo
                anticipoId={fila.id}
                codigo={fila.codigoAnticipo ?? `#${fila.id}`}
                alTerminar={(mensaje) => {
                  setResultado(mensaje ?? null);
                  setPanel(null);
                  alRendir();
                }}
                alCancelar={() => setPanel(null)}
              />
            )}

            {rindiendo && (
              <RendirFactura
                fila={fila}
                puedePartir={fila.puedePartir}
                alCancelar={() => setRindiendo(false)}
                alTerminar={(mensaje) => {
                  setResultado(mensaje ?? null);
                  setRindiendo(false);
                  setRefrescoDocs((n) => n + 1);
                  alRendir();
                }}
              />
            )}
          </td>
        </tr>
      )}
    </>
  );
}

/** Etiquetas de la situación, en el lenguaje de quien rinde. */
const ETIQUETA_SITUACION: Record<string, string> = {
  EN_APROBACION: 'En aprobación',
  // Aprobado; falta que un administrador genere el PDF y lo envíe a contabilidad para pagarlo.
  APROBADO: 'Listo para contabilidad',
  RECHAZADO: 'Rechazado',
  PAGO_POR_CONFIRMAR: 'Pago por confirmar',
  PENDIENTE_FACTURA: 'Pendiente de factura',
  EN_VALIDACION: 'Enviado a costos',
  CERRADO: 'Cerrado',
  ANULADO: 'Anulado',
};

const CLASE_SITUACION: Record<string, string> = {
  PAGO_POR_CONFIRMAR: 'chip-proceso',
  PENDIENTE_FACTURA: 'chip-pendiente',
  EN_VALIDACION: 'chip-proceso',
  CERRADO: 'chip-ok',
  ANULADO: 'chip-anulado',
  APROBADO: 'chip-proceso',
  RECHAZADO: 'chip-anulado',
};

/**
 * Pregunta si el anticipo ya se pagó. SharePoint no tiene constancia y la aplicación no puede
 * saberlo sola: ni el silencio ni haber rendido lo prueban, porque hay anticipos que se pagan
 * después de enviar la factura. Desde que alguien lo confirma, si aún no se rindió, cuenta como
 * pendiente de factura y puede bloquear.
 */
function ConfirmarPago({ fila, alConfirmar }: { fila: FilaHistorial; alConfirmar: () => void }) {
  const [ocupado, setOcupado] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function confirmar() {
    setOcupado(true);
    setError(null);
    try {
      await api.post(`/api/v1/anticipos/${fila.id}/confirmar-pago`, {});
      alConfirmar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo confirmar el pago.');
      setOcupado(false);
    }
  }

  return (
    <div className="aviso aviso-info confirmar-pago">
      <p>
        <strong>¿Ya se pagó este anticipo?</strong> Está aprobado y enviado a contabilidad, pero no
        consta la transferencia. Confírmelo cuando lo reciba; rendir la factura no lo confirma, y
        puede rendirla sin haberlo confirmado.
      </p>
      {error && <p className="mensaje-error">{error}</p>}
      <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={() => void confirmar()}>
        {ocupado ? 'Confirmando…' : 'Sí, ya se pagó'}
      </button>
    </div>
  );
}

function Dato({ etiqueta, valor }: { etiqueta: string; valor: string | null }) {
  return (
    <div>
      <dt>{etiqueta}</dt>
      <dd>{valor && valor.trim() !== '' ? valor : '—'}</dd>
    </div>
  );
}

// -------------------------------------------------------------------------------------
// Formato
// -------------------------------------------------------------------------------------

/**
 * Los limites del rango se envian como instantes, no como fechas sueltas.
 * `new Date('2026-08-21T00:00:00')`, sin zona, se interpreta en la del navegador, que es la
 * del usuario: un anticipo de las 23:00 en Lima entra en el dia que el usuario ve, no en el
 * siguiente como ocurriria tomando medianoche UTC.
 */
function inicioDelDia(fecha: string): string {
  return new Date(`${fecha}T00:00:00`).toISOString();
}

function finDelDia(fecha: string): string {
  return new Date(`${fecha}T23:59:59.999`).toISOString();
}

function formatearFecha(iso: string | null): string {
  if (!iso) return '—';
  const fecha = new Date(iso);
  if (Number.isNaN(fecha.getTime())) return '—';
  return fecha.toLocaleDateString('es-PE', {
    day: '2-digit',
    month: '2-digit',
    year: 'numeric',
    timeZone: 'America/Lima',
  });
}

/**
 * La lista guarda la moneda ya como simbolo ('US$', 'S/'), no como codigo ISO, asi que se
 * antepone tal cual. Traducir de USD/PEN seria inventar una convencion que el origen no usa.
 */
function formatearImporte(moneda: string | null, importe: number | null): string {
  if (importe === null || importe === undefined) return '—';
  return `${moneda ?? ''} ${importe.toLocaleString('es-PE', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })}`;
}

function juntar(...partes: (string | null)[]): string | null {
  const utiles = partes.filter((p): p is string => Boolean(p && p.trim() !== ''));
  if (utiles.length === 0) return null;
  // El area especifica repite la general cuando el area no se subdivide.
  return [...new Set(utiles)].join(' · ');
}

function claseEstado(estado: string | null): string {
  switch (estado) {
    case 'Rendido a contabilidad':
    case 'Aplicado':
      return 'chip-ok';
    case 'Pendiente':
      return 'chip-pendiente';
    case 'En revisión':
    case 'Enviado a costos':
      return 'chip-proceso';
    case 'Anulado':
      return 'chip-anulado';
    default:
      return '';
  }
}
