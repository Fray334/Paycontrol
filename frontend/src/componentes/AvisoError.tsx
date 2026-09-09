/**
 * Aviso de error con su codigo tecnico.
 *
 * El mensaje explica al usuario que hacer; el codigo, que ha pasado. Ocultar el segundo
 * convierte cualquier incidencia en una conversacion a ciegas: "no funciona" no permite
 * distinguir un codigo mal tecleado de una cuenta mal configurada. Solo se muestra en
 * desarrollo; en produccion queda en la consola del navegador.
 */
export function AvisoError({ mensaje, detalle }: { mensaje: string; detalle?: string | null }) {
  return (
    <div className="aviso aviso-error" role="alert">
      {mensaje}
      {detalle && import.meta.env.DEV && <code className="aviso-detalle">{detalle}</code>}
    </div>
  );
}
