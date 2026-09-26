import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { EstadoAvisos, ResultadoAvisos } from '../api/tipos';
import { DialogoConfirmacion } from './DialogoConfirmacion';

/**
 * Control de los avisos de pendientes (fase 3).
 *
 * Nada sale a nadie hasta que se activa aquí. Primero se prueba: todo llega al administrador que
 * la pide —un resumen con cada destinatario y lo que recibiría, y un ejemplo de cada tipo de
 * correo—. Activar manda en el acto el primer resumen a todos, así que pide confirmación.
 */
export function PanelAvisos() {
  const [estado, setEstado] = useState<EstadoAvisos | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState<string | null>(null);
  const [confirmando, setConfirmando] = useState(false);

  const consultar = useCallback(async () => {
    try {
      setEstado(await api.get<EstadoAvisos>('/api/v1/admin/avisos'));
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo consultar el estado de los avisos.');
    }
  }, []);

  useEffect(() => {
    void consultar();
  }, [consultar]);

  async function probar(completa: boolean) {
    setOcupado(completa ? 'completa' : 'prueba');
    setError(null);
    setAviso(null);
    try {
      const r = await api.post<ResultadoAvisos>(`/api/v1/admin/avisos/prueba?completa=${completa}`);
      setAviso(
        `Prueba enviada a su correo: ${r.correos} correos sobre ${r.destinatarios} destinatarios. ` +
          'A ninguno de ellos le ha llegado nada.',
      );
      await consultar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo enviar la prueba.');
    } finally {
      setOcupado(null);
    }
  }

  async function cambiar(modo: EstadoAvisos['modo']) {
    setOcupado(modo);
    setError(null);
    setAviso(null);
    try {
      const r = await api.post<ResultadoAvisos>('/api/v1/admin/avisos/modo', { modo });
      setConfirmando(false);
      setAviso(
        modo === 'ACTIVO'
          ? `Avisos activados. Primer resumen enviado: ${r.correos} correos.`
          : modo === 'APAGADO'
            ? 'Avisos apagados: no saldrá ningún correo.'
            : 'Avisos en prueba: los envíos programados no salen.',
      );
      await consultar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cambiar el modo.');
    } finally {
      setOcupado(null);
    }
  }

  const modo = estado?.modo;

  return (
    <>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {aviso && <div className="aviso aviso-info">{aviso}</div>}

      <div className="tarjeta">
        <h3>Avisos de pendientes por rendir</h3>
        <p className="texto-ayuda">
          Resumen semanal los lunes a las 8:00 con lo que cada persona tiene por rendir y los pagos
          por confirmar; recordatorio a 3 días del fin de la gracia y otro el día que vence.
          Los administradores reciben un resumen de su ámbito. Un pago por confirmar sigue así hasta
          que alguien lo confirme o se adjunte la constancia; nunca se da por hecho.
        </p>

        {estado && (
          <p>
            Estado:{' '}
            <span
              className={`chip ${modo === 'ACTIVO' ? 'chip-ok' : modo === 'APAGADO' ? 'chip-anulado' : 'chip-proceso'}`}
            >
              {modo === 'ACTIVO' ? 'Activos' : modo === 'APAGADO' ? 'Apagados' : 'En prueba'}
            </span>
            {estado.actualizadoPor && (
              <span className="texto-ayuda">
                {' '}
                · desde el{' '}
                {estado.actualizadoEn
                  ? new Date(estado.actualizadoEn).toLocaleString('es-PE', { dateStyle: 'medium', timeStyle: 'short' })
                  : '—'}{' '}
                por {estado.actualizadoPor}
              </span>
            )}
          </p>
        )}

        <div className="acciones-migracion">
          <button
            type="button"
            className="boton boton-secundario"
            disabled={ocupado != null}
            onClick={() => void probar(false)}
          >
            {ocupado === 'prueba' ? 'Enviando…' : 'Enviarme una prueba'}
          </button>
          <button
            type="button"
            className="boton boton-texto"
            disabled={ocupado != null}
            onClick={() => void probar(true)}
            title="Todos los correos, uno por destinatario, a su buzón"
          >
            {ocupado === 'completa' ? 'Enviando…' : 'Prueba completa (todos los correos)'}
          </button>
          {modo !== 'ACTIVO' && (
            <button
              type="button"
              className="boton boton-primario"
              disabled={ocupado != null}
              onClick={() => setConfirmando(true)}
            >
              Activar para todos
            </button>
          )}
          {modo === 'ACTIVO' && (
            <button
              type="button"
              className="boton boton-secundario"
              disabled={ocupado != null}
              onClick={() => void cambiar('PRUEBA')}
            >
              Volver a prueba
            </button>
          )}
          {modo !== 'APAGADO' && (
            <button
              type="button"
              className="boton boton-texto peligro"
              disabled={ocupado != null}
              onClick={() => void cambiar('APAGADO')}
            >
              Apagar
            </button>
          )}
        </div>
      </div>

      {estado && estado.recientes.length > 0 && (
        <div className="tarjeta">
          <h3>Últimos envíos</h3>
          <div className="contenedor-tabla">
            {/* tabla-historial, no tabla-facturas: esta tiene el reparto fijo de cuatro columnas de
                las facturas y la quinta, «Cuándo», se quedaba sin ancho, una letra por línea. */}
            <table className="tabla-historial">
              <thead>
                <tr>
                  <th>Destinatario</th>
                  <th>Tipo</th>
                  <th>Modo</th>
                  <th>Anticipos</th>
                  <th>Cuándo</th>
                </tr>
              </thead>
              <tbody>
                {estado.recientes.map((r, i) => (
                  <tr key={`${r.destinatario}-${r.tipo}-${i}`}>
                    <td className="celda-correo">{r.destinatario}</td>
                    <td>{ETIQUETA_TIPO[r.tipo] ?? r.tipo}</td>
                    <td>{r.modo === 'PRUEBA' ? 'Prueba' : 'Real'}</td>
                    <td>{r.anticipos}</td>
                    <td>{new Date(r.enviadoEn).toLocaleString('es-PE', { dateStyle: 'short', timeStyle: 'short' })}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {confirmando && (
        <DialogoConfirmacion
          titulo="¿Activar los avisos para todos?"
          advertencia={
            'Sale en el acto el primer resumen a cada ejecutivo y a quien registra, con sus pendientes y ' +
            'la pregunta de pago. ' +
            'Un correo enviado no se puede recuperar.'
          }
          etiquetaConfirmar="Sí, activar y enviar"
          ocupado={ocupado === 'ACTIVO'}
          alConfirmar={() => void cambiar('ACTIVO')}
          alCancelar={() => setConfirmando(false)}
        />
      )}
    </>
  );
}

const ETIQUETA_TIPO: Record<string, string> = {
  RESUMEN: 'Resumen',
  RESUMEN_ADMIN: 'Resumen de administración',
  POR_VENCER: 'Recordatorio (3 días)',
  VENCE_HOY: 'Vence hoy',
};
