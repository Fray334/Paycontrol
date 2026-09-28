import { RendirFactura } from '../componentes/RendirFactura';
import { SaldosAbiertos } from '../componentes/SaldosAbiertos';
import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { AccionReciente, DetalleExpediente, FilaBandeja } from '../api/tipos';
import { ETIQUETA_ESTADO } from '../api/expediente';
import { Desplegable } from '../componentes/Desplegable';
import { DocumentosAnticipo } from '../componentes/DocumentosAnticipo';
import { HistorialExpediente } from '../componentes/HistorialExpediente';
import { DialogoConfirmacion } from '../componentes/DialogoConfirmacion';

/**
 * Bandeja de un área del flujo documental.
 *
 * Las tres áreas comparten pantalla porque hacen lo mismo con nombres distintos: reciben un
 * expediente, miran sus documentos y lo pasan adelante o lo devuelven con un motivo. Lo único
 * que cambia son las acciones disponibles, y salen de la tabla de abajo.
 *
 * El alcance por área NO se filtra aquí: el backend solo devuelve lo que corresponde. Filtrar en
 * el navegador dejaría el contador diciendo una cosa y la lista otra, y bastaría con mirar la
 * respuesta de red para leer expedientes ajenos.
 */

export type ClaveBandeja = 'costos' | 'mesa-partes' | 'contabilidad';

interface Accion {
  clave: string;
  etiqueta: string;
  ruta: string;
  /** Un traslado hacia adelante no necesita motivo; una devolución sí. */
  exigeComentario: boolean;
  destacada?: boolean;
  peligro?: boolean;
  /** Acción sin vuelta atrás: se pide confirmarla en un diálogo con los datos del anticipo. */
  reconfirma?: { titulo: string; advertencia: string; etiqueta: string };
}

const ACCIONES: Record<ClaveBandeja, Accion[]> = {
  costos: [
    {
      clave: 'enviar',
      etiqueta: 'Conforme · enviar a Mesa de Partes',
      ruta: 'enviar-a-mesa-de-partes',
      exigeComentario: false,
      destacada: true,
    },
    {
      clave: 'observar',
      etiqueta: 'Observar',
      ruta: 'observar',
      exigeComentario: true,
    },
    {
      clave: 'devolver',
      etiqueta: 'Devolver a quien rindió',
      ruta: 'devolver-al-rendidor',
      exigeComentario: true,
      peligro: true,
    },
  ],
  'mesa-partes': [
    {
      clave: 'enviar',
      etiqueta: 'Conforme · enviar a Contabilidad',
      ruta: 'enviar-a-contabilidad',
      exigeComentario: false,
      destacada: true,
    },
    {
      clave: 'devolver',
      etiqueta: 'Devolver a Costos',
      ruta: 'devolver',
      exigeComentario: true,
      peligro: true,
    },
  ],
  contabilidad: [
    {
      clave: 'cerrar',
      etiqueta: 'Conforme · rendido a contabilidad',
      ruta: 'cerrar',
      exigeComentario: false,
      destacada: true,
      reconfirma: {
        titulo: '¿Cerrar este anticipo?',
        advertencia:
          'El anticipo quedará como «Rendido a contabilidad» en SharePoint y el expediente se dará '
          + 'por terminado. Es el último paso del circuito: no se puede deshacer desde la aplicación.',
        etiqueta: 'Sí, cerrar el anticipo',
      },
    },
    {
      clave: 'devolver',
      etiqueta: 'Devolver a Mesa de Partes',
      ruta: 'devolver',
      exigeComentario: true,
      peligro: true,
    },
  ],
};

const TITULO: Record<ClaveBandeja, string> = {
  costos: 'Costos',
  'mesa-partes': 'Mesa de Partes',
  contabilidad: 'Contabilidad',
};

const AYUDA: Record<ClaveBandeja, string> = {
  costos:
    'Revise la factura rendida. Si está conforme, adjunte el acta y la orden de compra antes de enviar a Mesa de Partes.',
  'mesa-partes':
    'Verifique el expediente y sus documentos contra sus sistemas antes de pasarlo a Contabilidad.',
  contabilidad:
    'Última revisión. Al dar conformidad, el anticipo queda como «Rendido a contabilidad» en SharePoint.',
};

interface FiltrosBandeja {
  q: string;
  sede: string;
  tipoOperacion: string;
  area: string;
  solicitante: string;
  desde: string;
  hasta: string;
}

const FILTROS_VACIOS: FiltrosBandeja = {
  q: '',
  sede: '',
  tipoOperacion: '',
  area: '',
  solicitante: '',
  desde: '',
  hasta: '',
};

/**
 * Día del anticipo en la zona horaria de quien mira, como «2026-09-14». Cortar el ISO por el
 * décimo carácter daría el día en UTC, y un anticipo de las 20:00 en Lima caería en el día
 * siguiente del filtro.
 */
function diaLocal(iso: string | null): string | null {
  if (!iso) return null;
  const d = new Date(iso);
  const m = String(d.getMonth() + 1).padStart(2, '0');
  const dia = String(d.getDate()).padStart(2, '0');
  return `${d.getFullYear()}-${m}-${dia}`;
}

const claveFiltros = (clave: ClaveBandeja) => `paycontrol.filtros.bandeja.${clave}`;

/** Minúsculas y sin tildes, para comparar como lo hace el buscador del historial. */
function normalizar(texto: string): string {
  return texto.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().trim();
}

/** El almacenamiento puede no estar disponible (modo privado, bloqueo del navegador). */
function leerFiltros(clave: ClaveBandeja): FiltrosBandeja {
  try {
    const guardado = sessionStorage.getItem(claveFiltros(clave));
    return guardado ? { ...FILTROS_VACIOS, ...JSON.parse(guardado) } : FILTROS_VACIOS;
  } catch {
    return FILTROS_VACIOS;
  }
}

function guardarFiltros(clave: ClaveBandeja, filtros: FiltrosBandeja) {
  try {
    sessionStorage.setItem(claveFiltros(clave), JSON.stringify(filtros));
  } catch {
    // Sin almacenamiento la bandeja funciona igual; solo no recuerda los filtros.
  }
}

/** Cuenta atrás legible: «quedan 12:04». */
function minutosYSegundos(segundos: number): string {
  const m = Math.floor(segundos / 60);
  const s = segundos % 60;
  return `quedan ${m}:${String(s).padStart(2, '0')}`;
}

export function Bandeja({ clave }: { clave: ClaveBandeja }) {
  const [filas, setFilas] = useState<FilaBandeja[] | null>(null);
  const [abierta, setAbierta] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [recargando, setRecargando] = useState(false);

  const [recientes, setRecientes] = useState<AccionReciente[]>([]);
  const [deshaciendo, setDeshaciendo] = useState<number | null>(null);

  // Los filtros sobreviven a salir y volver a la bandeja. Cambiar de módulo desmonta la
  // pantalla, y perder lo filtrado obligaba a rehacerlo cada vez que se consultaba el
  // historial en medio de una revisión. Se guardan por bandeja y solo mientras dure la
  // pestaña: filtros olvidados de ayer esconderían expedientes sin que nadie lo note.
  const [filtros, setFiltros] = useState<FiltrosBandeja>(() => leerFiltros(clave));
  useEffect(() => guardarFiltros(clave, filtros), [clave, filtros]);
  const cambiar = (campo: keyof FiltrosBandeja, valor: string) =>
    setFiltros((f) => ({ ...f, [campo]: valor }));

  const cargar = useCallback(async () => {
    setRecargando(true);
    try {
      const [lista, ultimas] = await Promise.all([
        api.get<FilaBandeja[]>(`/api/v1/expedientes/bandeja/${clave}`),
        api.get<AccionReciente[]>(`/api/v1/expedientes/recientes?bandeja=${clave}`),
      ]);
      setFilas(lista);
      setRecientes(ultimas);
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar la bandeja.');
      setFilas([]);
    } finally {
      setRecargando(false);
    }
  }, [clave]);

  useEffect(() => {
    void cargar();
    setAbierta(null);
  }, [cargar]);

  // La ventana para rectificar caduca sola: sin este repaso el boton seguiria ofreciendose
  // pasado el plazo y el servidor rechazaria la accion sin que se entienda por que.
  useEffect(() => {
    if (recientes.length === 0) return;
    const reloj = setInterval(() => {
      setRecientes((previas) =>
        previas
          .map((a) => ({ ...a, segundosRestantes: a.segundosRestantes - 1 }))
          .filter((a) => a.segundosRestantes > 0),
      );
    }, 1000);
    return () => clearInterval(reloj);
  }, [recientes.length]);

  async function deshacer(anticipoSpId: number) {
    setDeshaciendo(anticipoSpId);
    setError(null);
    try {
      await api.post(`/api/v1/expedientes/${anticipoSpId}/deshacer?bandeja=${clave}`);
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo deshacer la acción.');
    } finally {
      setDeshaciendo(null);
    }
  }

  // El filtrado es local a propósito: el backend ya devolvió solo lo que corresponde a esta
  // área, y esa lista es acotada. Pedirle al servidor en cada tecla no ganaría nada y añadiría
  // esperas en la única pantalla donde se trabaja a ritmo.
  //
  // Las opciones salen de lo que hay en la bandeja, no de un catálogo: un desplegable con
  // valores que aquí nunca devuelven nada hace dudar de si la lista está bien.
  const lista = filas ?? [];
  const opcionesDe = (valor: (f: FilaBandeja) => string | null) =>
    [...new Set(lista.map(valor).filter((v): v is string => Boolean(v)))].sort((x, y) =>
      x.localeCompare(y, 'es'),
    );
  const sedes = opcionesDe((f) => f.sede);
  const tipos = opcionesDe((f) => f.tipoOperacion);
  const areas = opcionesDe((f) => f.areaGeneral);
  const solicitantes = opcionesDe((f) => f.solicitante);

  // Cada palabra por separado, en cualquier orden y sin tildes: «5012 maersk» encuentra el
  // VB5012-08-26 de MAERSK.
  const terminos = normalizar(filtros.q).split(/\s+/).filter(Boolean);
  const visibles = lista.filter((f) => {
    if (filtros.sede && f.sede !== filtros.sede) return false;
    if (filtros.tipoOperacion && f.tipoOperacion !== filtros.tipoOperacion) return false;
    if (filtros.area && f.areaGeneral !== filtros.area) return false;
    if (filtros.solicitante && f.solicitante !== filtros.solicitante) return false;
    const dia = diaLocal(f.fecha);
    if (filtros.desde && (!dia || dia < filtros.desde)) return false;
    if (filtros.hasta && (!dia || dia > filtros.hasta)) return false;
    if (terminos.length === 0) return true;
    // Todo lo que la tarjeta muestra, y un poco más: si algo se ve, se encuentra.
    const texto = normalizar(
      [
        f.codigoAnticipo, String(f.anticipoSpId), f.solicitante, f.emailUsuario, f.razonSocial,
        f.cliente, f.referenciaBl, f.referenciaBk, f.integral, f.nFactura, f.areaGeneral, f.area,
        f.sede, f.tipoOperacion, f.moneda, f.ultimaObservacion,
        ETIQUETA_ESTADO[f.estado] ?? f.estado,
        f.importe == null ? null : String(f.importe),
      ]
        .filter((v) => v != null)
        .join(' '),
    );
    return terminos.every((t) => texto.includes(t));
  });

  const filtrando = Object.values(filtros).some((v) => v.trim() !== '');

  return (
    <div className="bandeja">
      <div className="cabecera-formulario">
        <div>
          {/* El recuento va en el titulo porque es el dato que se busca al abrir la bandeja:
              sin el hay que desplazarse hasta el final para saber cuanto trabajo hay. */}
          <h2>
            {TITULO[clave]}
            {filas !== null && (
              <span className="conteo-bandeja">
                {filtrando ? `${visibles.length} de ${filas.length}` : filas.length}
              </span>
            )}
          </h2>
          <p className="texto-ayuda">{AYUDA[clave]}</p>
        </div>
        {/* Recargar los mismos datos no cambia nada en pantalla, asi que sin este estado el
            boton parecia averiado. */}
        <button
          type="button"
          className="boton boton-texto"
          onClick={() => void cargar()}
          disabled={recargando}
        >
          {recargando ? 'Actualizando…' : 'Actualizar'}
        </button>
      </div>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      {/* Tras devolver un expediente este sale de la bandeja, asi que la rectificacion tiene
          que vivir aqui: es el unico sitio donde quien se equivoco lo vuelve a encontrar. */}
      {recientes.length > 0 && (
        <div className="tarjeta acciones-recientes">
          <h3>Acabas de mover</h3>
          <p className="texto-ayuda">
            Tienes 5 minutos para deshacerlo, mientras el expediente siga donde lo dejaste.
          </p>
          <ul className="lista-recientes">
            {recientes.map((a) => (
              <li key={a.anticipoSpId}>
                <div>
                  <strong>{a.codigoAnticipo ?? `#${a.anticipoSpId}`}</strong>{' '}
                  <span className="chip chip-pendiente">
                    {ETIQUETA_ESTADO[a.estadoNuevo] ?? a.estadoNuevo}
                  </span>
                  {a.comentario && <p className="linea-comentario">{a.comentario}</p>}
                </div>
                <div className="reciente-acciones">
                  <span className="texto-ayuda">{minutosYSegundos(a.segundosRestantes)}</span>
                  <button
                    type="button"
                    className="boton boton-secundario"
                    onClick={() => void deshacer(a.anticipoSpId)}
                    disabled={deshaciendo === a.anticipoSpId}
                  >
                    {deshaciendo === a.anticipoSpId ? 'Deshaciendo…' : 'Deshacer'}
                  </button>
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}

      {filas === null && <div className="cargando">Cargando expedientes…</div>}

      {filas?.length === 0 && (
        <div className="tarjeta">
          <p className="texto-ayuda">No hay expedientes esperando en esta bandeja.</p>
        </div>
      )}

      {filas !== null && filas.length > 0 && (
        <div className="panel-filtros">
          <div className="rejilla-filtros">
            <div className="campo campo-ancho">
              <label htmlFor={`${clave}-q`}>Buscar</label>
              <input
                id={`${clave}-q`}
                type="search"
                value={filtros.q}
                onChange={(e) => cambiar('q', e.target.value)}
                placeholder="Código o número, beneficiario, BL/BK, Integral, cliente, sede, factura…"
              />
            </div>
            <Desplegable
              id={`${clave}-sede`}
              etiqueta="Sede"
              valor={filtros.sede}
              opciones={sedes}
              alCambiar={(v) => cambiar('sede', v)}
            />
            <Desplegable
              id={`${clave}-tipo`}
              etiqueta="Tipo de operación"
              valor={filtros.tipoOperacion}
              opciones={tipos}
              alCambiar={(v) => cambiar('tipoOperacion', v)}
            />
            <Desplegable
              id={`${clave}-area`}
              etiqueta="Área"
              valor={filtros.area}
              opciones={areas}
              alCambiar={(v) => cambiar('area', v)}
            />
            <Desplegable
              id={`${clave}-solicitante`}
              etiqueta="Solicitante"
              valor={filtros.solicitante}
              opciones={solicitantes}
              alCambiar={(v) => cambiar('solicitante', v)}
            />
            <div className="campo">
              <label htmlFor={`${clave}-desde`}>Desde</label>
              <input
                id={`${clave}-desde`}
                type="date"
                value={filtros.desde}
                max={filtros.hasta || undefined}
                onChange={(e) => cambiar('desde', e.target.value)}
              />
            </div>
            <div className="campo">
              <label htmlFor={`${clave}-hasta`}>Hasta</label>
              <input
                id={`${clave}-hasta`}
                type="date"
                value={filtros.hasta}
                min={filtros.desde || undefined}
                onChange={(e) => cambiar('hasta', e.target.value)}
              />
            </div>
          </div>

          <div className="pie-filtros">
            <span className="resumen-total">
              {filtrando
                ? `${visibles.length} de ${lista.length} expedientes`
                : `${lista.length} expedientes`}
            </span>
            {filtrando && (
              <button
                type="button"
                className="boton boton-texto"
                onClick={() => setFiltros(FILTROS_VACIOS)}
              >
                Limpiar filtros
              </button>
            )}
          </div>
        </div>
      )}

      {clave === 'costos' && <SaldosAbiertos />}

      {filas !== null && filas.length > 0 && visibles.length === 0 && (
        <div className="tarjeta">
          <p className="texto-ayuda">Ningún expediente coincide con la búsqueda.</p>
        </div>
      )}

      {visibles.map((f) => (
        <article key={f.anticipoSpId} className="tarjeta expediente">
          <header className="expediente-cabecera">
            <div>
              <strong>{f.codigoAnticipo ?? `#${f.anticipoSpId}`}</strong>
              <span className="chip chip-pendiente">{ETIQUETA_ESTADO[f.estado] ?? f.estado}</span>
            </div>
            <button
              type="button"
              className="boton boton-texto"
              onClick={() => setAbierta((a) => (a === f.anticipoSpId ? null : f.anticipoSpId))}
              aria-expanded={abierta === f.anticipoSpId}
            >
              {abierta === f.anticipoSpId ? 'Cerrar' : 'Revisar'}
            </button>
          </header>

          {/* Los campos que pidió el área para poder revisar sin abrir el detalle. Los vacíos
              no se pintan: una rejilla llena de guiones esconde los que sí traen dato. */}
          <dl className="detalle-anticipo">
            <Dato etiqueta="Beneficiario" valor={f.razonSocial} />
            <Dato
              etiqueta="Importe"
              valor={f.importe != null ? `${f.moneda ?? ''} ${Number(f.importe).toFixed(2)}` : null}
            />
            <Dato etiqueta="Solicitante" valor={f.solicitante} />
            <Dato etiqueta="Registrado por" valor={f.emailUsuario} />
            <Dato etiqueta="Cliente" valor={f.cliente} />
            <Dato etiqueta="Referencia (BL)" valor={f.referenciaBl} />
            <Dato etiqueta="Referencia BK" valor={f.referenciaBk} />
            <Dato etiqueta="Integral" valor={f.integral} />
            <Dato etiqueta="N.º de factura" valor={f.nFactura} />
            <Dato etiqueta="Área" valor={f.areaGeneral} />
            <Dato etiqueta="Sede" valor={f.sede} />
            <Dato etiqueta="En esta casilla desde" valor={fecha(f.actualizadoEn)} />
            <Dato etiqueta="Documentos" valor={String(f.documentos)} />
          </dl>

          {f.ultimaObservacion && (
            <p className="ultima-observacion">
              <strong>Última observación:</strong> {f.ultimaObservacion}
            </p>
          )}

          {abierta === f.anticipoSpId && (
            <Revision clave={clave} fila={f} alCambiar={cargar} />
          )}
        </article>
      ))}
    </div>
  );
}

function Revision({
  clave,
  fila,
  alCambiar,
}: {
  clave: ClaveBandeja;
  fila: FilaBandeja;
  alCambiar: () => Promise<void>;
}) {
  const [comentario, setComentario] = useState('');
  const [enCurso, setEnCurso] = useState<string | null>(null);
  const [porConfirmar, setPorConfirmar] = useState<Accion | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [refresco, setRefresco] = useState(0);
  const [subiendoFactura, setSubiendoFactura] = useState(false);

  async function ejecutar(accion: Accion) {
    setPorConfirmar(null);
    setEnCurso(accion.clave);
    setError(null);
    try {
      await api.post<DetalleExpediente>(
        `/api/v1/expedientes/${fila.anticipoSpId}/${accion.ruta}`,
        { comentario: comentario.trim() },
      );
      setComentario('');
      setRefresco((n) => n + 1);
      await alCambiar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo completar la acción.');
    } finally {
      setEnCurso(null);
    }
  }

  const acciones = ACCIONES[clave];

  return (
    <div className="revision">
      {/* Costos es la única área que aporta documentos; en las demás el bloque solo permite
          consultarlos, porque el backend rechaza el acta y la OC de cualquier otro rol. */}
      <DocumentosAnticipo
        anticipoId={fila.anticipoSpId}
        key={refresco}
        tiposPermitidos={clave === 'costos' ? ['ACTA', 'ORDEN_COMPRA'] : []}
      />

      <HistorialExpediente anticipoId={fila.anticipoSpId} refresco={refresco} />

      {/* Anticipo directo en la bandeja de Costos: Costos puede adjuntar o corregir la factura.
          Muchas veces lo piden ellos mismos; sin esto tenían que devolvérselo a sí mismos. */}
      {clave === 'costos' && fila.tipoAnticipo === 'Anticipo directo' && !subiendoFactura && (
        <div className="acciones">
          <button type="button" className="boton boton-secundario" onClick={() => setSubiendoFactura(true)}>
            Adjuntar o corregir factura
          </button>
        </div>
      )}
      {subiendoFactura && (
        <RendirFactura
          fila={{ id: fila.anticipoSpId, codigoAnticipo: fila.codigoAnticipo, moneda: fila.moneda }}
          alCancelar={() => setSubiendoFactura(false)}
          alTerminar={() => {
            setSubiendoFactura(false);
            setRefresco((n) => n + 1);
            void alCambiar();
          }}
        />
      )}

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      <label htmlFor={`c-${fila.anticipoSpId}`} className="etiqueta-comentario">
        Comentario
      </label>
      <textarea
        id={`c-${fila.anticipoSpId}`}
        value={comentario}
        rows={3}
        onChange={(e) => setComentario(e.target.value)}
        placeholder="Obligatorio para observar o devolver; opcional al dar conformidad."
      />

      {porConfirmar?.reconfirma && (
        <DialogoConfirmacion
          titulo={porConfirmar.reconfirma.titulo}
          advertencia={porConfirmar.reconfirma.advertencia}
          datos={[
            ['Anticipo', fila.codigoAnticipo ?? `#${fila.anticipoSpId}`],
            ['Importe', fila.importe == null ? '—' : `${fila.moneda ?? ''} ${Number(fila.importe).toFixed(2)}`],
            ['Beneficiario', fila.razonSocial ?? '—'],
            ['Solicitante', fila.solicitante ?? fila.emailUsuario ?? '—'],
          ]}
          etiquetaConfirmar={porConfirmar.reconfirma.etiqueta}
          ocupado={enCurso != null}
          alConfirmar={() => void ejecutar(porConfirmar)}
          alCancelar={() => setPorConfirmar(null)}
        />
      )}

      <div className="acciones">
        {acciones.map((a) => (
          <button
            key={a.clave}
            type="button"
            className={`boton ${a.destacada ? 'boton-primario' : a.peligro ? 'boton-texto peligro' : 'boton-secundario'}`}
            disabled={enCurso != null || (a.exigeComentario && comentario.trim().length < 10)}
            title={
              a.exigeComentario && comentario.trim().length < 10
                ? 'Escriba el motivo (al menos 10 caracteres)'
                : undefined
            }
            onClick={() => (a.reconfirma ? setPorConfirmar(a) : void ejecutar(a))}
          >
            {enCurso === a.clave ? 'Procesando…' : a.etiqueta}
          </button>
        ))}
      </div>
    </div>
  );
}

function Dato({ etiqueta, valor }: { etiqueta: string; valor: string | null }) {
  return (
    <div>
      <dt>{etiqueta}</dt>
      <dd>{valor ?? '—'}</dd>
    </div>
  );
}

function fecha(iso: string | null): string | null {
  if (!iso) return null;
  return new Date(iso).toLocaleString('es-PE', { dateStyle: 'medium', timeStyle: 'short' });
}
