import { useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { Area, AreaGeneral, EstadoElegibilidad } from '../api/tipos';

/**
 * Seleccion de area, equivalente a Screen2 de la Power App.
 *
 * Ademas de elegir area, consulta si el usuario puede solicitar. Avisar aqui evita que
 * rellene todo el formulario y se encuentre el bloqueo al pulsar Enviar.
 */
export function SeleccionArea({
  alContinuar,
  alVerHistorial,
}: {
  alContinuar: (general: AreaGeneral, etiqueta: string, claveAprobacion: string) => void;
  alVerHistorial: () => void;
}) {
  const [areas, setAreas] = useState<AreaGeneral[]>([]);
  const [subareas, setSubareas] = useState<Area[]>([]);
  const [claveArea, setClaveArea] = useState('');
  const [subarea, setSubarea] = useState('');
  const [elegibilidad, setElegibilidad] = useState<EstadoElegibilidad | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [cargando, setCargando] = useState(true);

  useEffect(() => {
    const control = new AbortController();
    Promise.all([
      api.get<AreaGeneral[]>('/api/v1/catalogos/areas', control.signal),
      api.get<EstadoElegibilidad>('/api/v1/solicitudes/elegibilidad', control.signal),
    ])
      .then(([listaAreas, estado]) => {
        setAreas(listaAreas);
        setElegibilidad(estado);
      })
      .catch((e) => {
        if ((e as Error).name !== 'AbortError') {
          setError(e instanceof ErrorApi ? e.message : 'No se pudieron cargar los datos.');
        }
      })
      .finally(() => setCargando(false));
    return () => control.abort();
  }, []);

  useEffect(() => {
    setSubarea('');
    if (!claveArea) {
      setSubareas([]);
      return;
    }
    const control = new AbortController();
    api
      .get<Area[]>(`/api/v1/catalogos/areas/${claveArea}/subareas`, control.signal)
      .then(setSubareas)
      .catch(() => setSubareas([]));
    return () => control.abort();
  }, [claveArea]);

  const general = areas.find((a) => a.clave === claveArea);
  const subareaElegida = subareas.find((s) => s.etiqueta === subarea);

  // Sin subarea explicita se toma la primera, que es la que define la cadena de aprobacion.
  const resuelta = general?.requiereSubarea ? subareaElegida : subareas[0];
  const listo = Boolean(general) && Boolean(resuelta);
  const bloqueado = elegibilidad?.bloqueado ?? false;

  return (
    <>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      {bloqueado && (
        <div className="aviso aviso-bloqueo" role="alert">
          <strong>No puede registrar nuevas solicitudes.</strong>
          <p>{elegibilidad?.mensaje}</p>
          {elegibilidad && elegibilidad.detalle.length > 0 && (
            <ul className="lista-pendientes">
              {elegibilidad.detalle.slice(0, 5).map((p) => (
                <li key={p.spId}>
                  {p.codigoAnticipo ?? `#${p.spId}`} · {p.razonSocial} · {p.moneda}{' '}
                  {p.importe?.toFixed(2)} · {p.diasTranscurridos} días sin rendir
                </li>
              ))}
              {elegibilidad.detalle.length > 5 && (
                <li>… y {elegibilidad.detalle.length - 5} más</li>
              )}
            </ul>
          )}
          <p className="texto-ayuda">
            Adjunte la factura desde el historial o registre una justificación.
          </p>
        </div>
      )}

      <div className="tarjeta tarjeta-seleccion">
        <h2>Seleccione su área</h2>
        <p className="texto-ayuda">
          El área determina los conceptos disponibles y la cadena de aprobación.
        </p>

        {cargando ? (
          <div className="cargando">Cargando áreas…</div>
        ) : (
          <div className="formulario">
            <label htmlFor="area-general">Área general</label>
            <select
              id="area-general"
              value={claveArea}
              onChange={(e) => setClaveArea(e.target.value)}
            >
              <option value="">Seleccione…</option>
              {areas.map((a) => (
                <option key={a.clave} value={a.clave}>
                  {a.etiqueta}
                </option>
              ))}
            </select>

            {general?.requiereSubarea && (
              <>
                <label htmlFor="subarea">Área específica</label>
                <select id="subarea" value={subarea} onChange={(e) => setSubarea(e.target.value)}>
                  <option value="">Seleccione…</option>
                  {subareas.map((s) => (
                    <option key={s.id} value={s.etiqueta}>
                      {s.etiqueta}
                    </option>
                  ))}
                </select>
              </>
            )}

            <div className="acciones">
              <button
                type="button"
                className="boton boton-primario"
                disabled={!listo || bloqueado}
                title={bloqueado ? 'Debe regularizar sus pendientes antes de solicitar' : undefined}
                onClick={() =>
                  general && resuelta && alContinuar(general, resuelta.etiqueta, resuelta.claveAprobacion)
                }
              >
                Nueva solicitud
              </button>
              <button
                type="button"
                className="boton boton-secundario"
                onClick={alVerHistorial}
              >
                Ver historial
              </button>
            </div>
          </div>
        )}
      </div>
    </>
  );
}
