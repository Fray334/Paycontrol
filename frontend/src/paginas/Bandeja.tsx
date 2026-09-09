import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { DetalleExpediente, FilaBandeja } from '../api/tipos';
import { DocumentosAnticipo } from '../componentes/DocumentosAnticipo';
import { HistorialExpediente } from '../componentes/HistorialExpediente';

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

const ETIQUETA_ESTADO: Record<string, string> = {
  EN_COSTOS: 'En Costos',
  OBSERVADO_POR_COSTOS: 'Observado por Costos',
  EN_MESA_PARTES: 'En Mesa de Partes',
  OBSERVADO_POR_MESA: 'Observado por Mesa de Partes',
  EN_CONTABILIDAD: 'En Contabilidad',
  OBSERVADO_POR_CONTABILIDAD: 'Observado por Contabilidad',
  CERRADO: 'Rendido a contabilidad',
};

export function Bandeja({ clave }: { clave: ClaveBandeja }) {
  const [filas, setFilas] = useState<FilaBandeja[] | null>(null);
  const [abierta, setAbierta] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);

  const cargar = useCallback(async () => {
    try {
      setFilas(await api.get<FilaBandeja[]>(`/api/v1/expedientes/bandeja/${clave}`));
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar la bandeja.');
      setFilas([]);
    }
  }, [clave]);

  useEffect(() => {
    void cargar();
    setAbierta(null);
  }, [cargar]);

  return (
    <div className="bandeja">
      <div className="cabecera-formulario">
        <div>
          <h2>{TITULO[clave]}</h2>
          <p className="texto-ayuda">{AYUDA[clave]}</p>
        </div>
        <button type="button" className="boton boton-texto" onClick={() => void cargar()}>
          Actualizar
        </button>
      </div>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      {filas === null && <div className="cargando">Cargando expedientes…</div>}

      {filas?.length === 0 && (
        <div className="tarjeta">
          <p className="texto-ayuda">No hay expedientes esperando en esta bandeja.</p>
        </div>
      )}

      {filas?.map((f) => (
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

          <dl className="detalle-anticipo">
            <Dato etiqueta="Beneficiario" valor={f.razonSocial} />
            <Dato
              etiqueta="Importe"
              valor={f.importe != null ? `${f.moneda ?? ''} ${Number(f.importe).toFixed(2)}` : null}
            />
            <Dato etiqueta="Solicitante" valor={f.solicitante} />
            <Dato etiqueta="Área" valor={f.areaGeneral} />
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
  const [error, setError] = useState<string | null>(null);
  const [refresco, setRefresco] = useState(0);

  async function ejecutar(accion: Accion) {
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
            onClick={() => void ejecutar(a)}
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
