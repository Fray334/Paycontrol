import { useEffect, useState } from 'react';
import { api } from '../api/cliente';
import type { DetalleExpediente } from '../api/tipos';

/**
 * Recorrido del expediente por las áreas.
 *
 * Es el registro que da sentido al módulo: quién lo movió, cuándo y por qué. Nada se edita ni se
 * borra, así que una observación sigue visible después de subsanarla — que es justamente lo que
 * permite reconstruir por qué un anticipo tardó tres semanas.
 */

const ETIQUETA_TIPO: Record<string, string> = {
  ENVIO: 'Rendido',
  SUBSANACION: 'Subsanado',
  OBSERVACION: 'Observado',
  DEVOLUCION: 'Devuelto',
  VISTO_BUENO: 'Conforme',
  CIERRE: 'Cerrado',
  REVERSION: 'Deshecho',
  EDICION: 'Corregido',
  RESPUESTA: 'Respondido',
  SINCRONIZACION: 'Desde SharePoint',
  ANULACION: 'Anulado',
  REASIGNACION: 'Reasignado',
};

const CLASE_TIPO: Record<string, string> = {
  OBSERVACION: 'chip-pendiente',
  DEVOLUCION: 'chip-anulado',
  VISTO_BUENO: 'chip-ok',
  CIERRE: 'chip-ok',
  ANULACION: 'chip-anulado',
  REASIGNACION: 'chip-proceso',
};

export function HistorialExpediente({
  anticipoId,
  refresco = 0,
}: {
  anticipoId: number;
  refresco?: number;
}) {
  const [detalle, setDetalle] = useState<DetalleExpediente | null>(null);

  useEffect(() => {
    const control = new AbortController();
    api
      .get<DetalleExpediente>(`/api/v1/expedientes/${anticipoId}`, control.signal)
      .then(setDetalle)
      .catch(() => setDetalle(null));
    return () => control.abort();
  }, [anticipoId, refresco]);

  if (!detalle || detalle.historial.length === 0) {
    return null;
  }

  return (
    <section className="historial-expediente">
      <h4>Recorrido</h4>
      <ol className="linea-tiempo">
        {detalle.historial.map((e) => (
          <li key={e.id}>
            <span className={`chip ${CLASE_TIPO[e.tipo] ?? ''}`}>
              {ETIQUETA_TIPO[e.tipo] ?? e.tipo}
            </span>
            <div>
              <p className="linea-actor">
                {e.actorEmail} · {e.actorRol.replace('_', ' ').toLowerCase()} ·{' '}
                {new Date(e.creadoEn).toLocaleString('es-PE', {
                  dateStyle: 'medium',
                  timeStyle: 'short',
                })}
              </p>
              {e.comentario && <p className="linea-comentario">{e.comentario}</p>}
            </div>
          </li>
        ))}
      </ol>
    </section>
  );
}
