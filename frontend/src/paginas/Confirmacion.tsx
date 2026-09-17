import type { SolicitudRespuesta } from '../api/tipos';

/**
 * Confirmacion tras registrar la solicitud.
 *
 * Equivale a Screen1 de la Power App, sin su temporizador de 8 segundos: la navegacion
 * automatica impedia leer el codigo de anticipo, que es justo el dato que el usuario
 * necesita anotar. Aqui se queda hasta que decida.
 */
export function Confirmacion({
  respuesta,
  alNuevaSolicitud,
  alVerHistorial,
}: {
  respuesta: SolicitudRespuesta;
  alNuevaSolicitud: () => void;
  alVerHistorial: () => void;
}) {
  const fecha = new Date(respuesta.fecha);

  return (
    <div className="tarjeta tarjeta-confirmacion">
      <div className="marca-exito" aria-hidden="true">
        ✓
      </div>

      <h2>Solicitud registrada</h2>
      <p className="texto-ayuda">{respuesta.mensaje}</p>

      <dl className="resumen">
        <div>
          <dt>Código de anticipo</dt>
          <dd className="destacado">{respuesta.codigoAnticipo ?? 'Se asignará en breve'}</dd>
        </div>
        <div>
          <dt>Número de registro</dt>
          <dd>{respuesta.id}</dd>
        </div>
        <div>
          <dt>Fecha</dt>
          <dd>
            {fecha.toLocaleString('es-PE', {
              dateStyle: 'short',
              timeStyle: 'short',
              timeZone: 'America/Lima',
            })}
          </dd>
        </div>
        <div>
          <dt>Integral</dt>
          {/* El Integral se busca después de registrar, porque la consulta al libro de Excel
              era casi todo el tiempo del envío. Decir «no encontrado» aquí sería falso: todavía
              no se ha buscado. */}
          <dd>{respuesta.integral ?? 'Se completa en unos segundos; lo verá en el historial'}</dd>
        </div>
      </dl>

      <div className="aviso aviso-bloqueo">{respuesta.avisoHorario}</div>

      <p className="texto-ayuda">
        Cuando se efectúe el pago deberá adjuntar la factura desde el historial. Mientras
        tenga anticipos sin rendir no podrá registrar nuevas solicitudes.
      </p>

      <div className="acciones">
        <button type="button" className="boton boton-primario" onClick={alVerHistorial}>
          Ver historial
        </button>
        <button type="button" className="boton boton-secundario" onClick={alNuevaSolicitud}>
          Nueva solicitud
        </button>
      </div>
    </div>
  );
}
