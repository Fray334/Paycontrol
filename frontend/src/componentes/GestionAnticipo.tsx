import { useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { FilaHistorial, OpcionesGestion } from '../api/tipos';
import { DialogoConfirmacion } from './DialogoConfirmacion';

/**
 * Anular o reasignar un anticipo: solo el administrador general y el del área del anticipo.
 *
 * El servidor vuelve a comprobar el permiso con el anticipo en la mano; aquí solo se decide si se
 * ofrece. Las dos acciones piden motivo: quedan en el historial, y «lo anuló un administrador» sin
 * decir por qué no le sirve a nadie que lo mire después.
 */
export function GestionAnticipo({
  fila,
  modo,
  alTerminar,
  alCancelar,
}: {
  fila: FilaHistorial;
  modo: 'anular' | 'reasignar';
  alTerminar: () => void;
  alCancelar: () => void;
}) {
  const [opciones, setOpciones] = useState<OpcionesGestion | null>(null);
  const [solicitante, setSolicitante] = useState('');
  const [filtro, setFiltro] = useState('');
  const [motivo, setMotivo] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [errores, setErrores] = useState<Record<string, string>>({});
  const [confirmando, setConfirmando] = useState(false);
  const [ocupado, setOcupado] = useState(false);

  useEffect(() => {
    const control = new AbortController();
    api
      .get<OpcionesGestion>(`/api/v1/anticipos/${fila.id}/gestion`, control.signal)
      .then(setOpciones)
      .catch((e) => {
        if ((e as Error).name === 'AbortError') return;
        setError(e instanceof ErrorApi ? e.message : 'No se pudieron cargar las opciones.');
      });
    return () => control.abort();
  }, [fila.id]);

  const visibles = (opciones?.ejecutivos ?? []).filter(
    (n) => n !== opciones?.solicitanteActual && n.toLowerCase().includes(filtro.trim().toLowerCase()),
  );

  function validar(): boolean {
    const fallos: Record<string, string> = {};
    if (motivo.trim().length < 5) fallos.motivo = 'Explique el motivo (al menos 5 caracteres)';
    if (modo === 'reasignar' && !solicitante) fallos.solicitante = 'Elija el ejecutivo';
    setErrores(fallos);
    return Object.keys(fallos).length === 0;
  }

  async function ejecutar() {
    setOcupado(true);
    setError(null);
    try {
      if (modo === 'anular') {
        await api.post(`/api/v1/anticipos/${fila.id}/anular`, { motivo: motivo.trim() });
      } else {
        await api.post(`/api/v1/anticipos/${fila.id}/reasignar`, { solicitante, motivo: motivo.trim() });
      }
      alTerminar();
    } catch (e) {
      setConfirmando(false);
      if (e instanceof ErrorApi) {
        setError(e.message);
        if (e.campos) setErrores(e.campos);
      } else {
        setError(modo === 'anular' ? 'No se pudo anular.' : 'No se pudo reasignar.');
      }
    } finally {
      setOcupado(false);
    }
  }

  const codigo = fila.codigoAnticipo ?? `#${fila.id}`;
  const noSePuede = opciones && !(modo === 'anular' ? opciones.puedeAnular : opciones.puedeReasignar);

  return (
    <section className="rendicion">
      <h4>
        {modo === 'anular' ? 'Anular' : 'Reasignar'} {codigo}
      </h4>
      <p className="texto-ayuda">
        {modo === 'anular'
          ? 'Queda «Anulado» en SharePoint, deja de contar como pendiente y, si ya se había rendido, ' +
            'se cierra su expediente. Tendrá 5 minutos para deshacerlo.'
          : 'Pasa a otro ejecutivo la responsabilidad de rendirlo: su bloqueo y las cifras del tablero ' +
            'lo contarán a él. Quien lo registró no cambia.'}
      </p>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {!opciones && !error && <p className="texto-ayuda">Cargando…</p>}
      {noSePuede && <div className="aviso aviso-info">{opciones?.motivoNoAnulable}</div>}

      {opciones && !noSePuede && (
        <>
          {modo === 'reasignar' && (
            <div className="campos-correccion">
              <div className="campo">
                <label>Ejecutivo actual</label>
                <p className="valor-fijo">{opciones.solicitanteActual ?? '—'}</p>
              </div>
              <div className={`campo${errores.solicitante ? ' con-error' : ''}`}>
                <label htmlFor={`ra-${fila.id}`}>Nuevo ejecutivo</label>
                {opciones.ejecutivos.length > 12 && (
                  <input
                    type="search"
                    placeholder="Filtrar por nombre…"
                    value={filtro}
                    disabled={ocupado}
                    onChange={(e) => setFiltro(e.target.value)}
                  />
                )}
                <select
                  id={`ra-${fila.id}`}
                  value={solicitante}
                  disabled={ocupado}
                  onChange={(e) => setSolicitante(e.target.value)}
                >
                  <option value="">Seleccione…</option>
                  {visibles.map((n) => (
                    <option key={n} value={n}>
                      {n}
                    </option>
                  ))}
                </select>
                {errores.solicitante && <p className="mensaje-error">{errores.solicitante}</p>}
              </div>
            </div>
          )}

          <div className={`campo campo-comentario${errores.motivo ? ' con-error' : ''}`}>
            <label htmlFor={`mo-${fila.id}`}>Motivo</label>
            <textarea
              id={`mo-${fila.id}`}
              rows={3}
              maxLength={500}
              value={motivo}
              disabled={ocupado}
              onChange={(e) => setMotivo(e.target.value)}
              placeholder={
                modo === 'anular'
                  ? 'Por ejemplo: se registró dos veces; el válido es el VB5343-09-26.'
                  : 'Por ejemplo: el ejecutivo dejó la cuenta; la lleva ahora su reemplazo.'
              }
            />
            {errores.motivo && <p className="mensaje-error">{errores.motivo}</p>}
          </div>
        </>
      )}

      <div className="acciones">
        {opciones && !noSePuede && (
          <button
            type="button"
            className={`boton ${modo === 'anular' ? 'boton-peligro-solido' : 'boton-primario'}`}
            disabled={ocupado}
            onClick={() => {
              if (!validar()) return;
              if (modo === 'anular') setConfirmando(true);
              else void ejecutar();
            }}
          >
            {ocupado ? 'Guardando…' : modo === 'anular' ? 'Anular anticipo' : 'Reasignar'}
          </button>
        )}
        <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={alCancelar}>
          Cancelar
        </button>
      </div>

      {confirmando && (
        <DialogoConfirmacion
          titulo={`¿Anular ${codigo}?`}
          advertencia="Queda «Anulado» en SharePoint y deja de contar como pendiente. Dispondrá de 5 minutos para deshacerlo."
          datos={[
            ['Beneficiario', fila.razonSocial ?? '—'],
            ['Importe', fila.importe == null ? '—' : `${fila.moneda ?? ''} ${Number(fila.importe).toFixed(2)}`],
            ['Ejecutivo', fila.solicitante ?? '—'],
            ['Estado actual', fila.estado ?? '—'],
            ['Motivo', motivo.trim()],
          ]}
          etiquetaConfirmar="Sí, anular"
          peligro
          ocupado={ocupado}
          alConfirmar={() => void ejecutar()}
          alCancelar={() => setConfirmando(false)}
        />
      )}
    </section>
  );
}

/**
 * Aviso tras anular, con la cuenta atrás de los 5 minutos para deshacer. La cuenta la lleva el
 * navegador desde lo que dijo el servidor; al llegar a cero el botón desaparece, y si alguien lo
 * pulsa en el último segundo es el servidor quien decide.
 */
export function DeshacerAnulacion({
  fila,
  alTerminar,
}: {
  fila: FilaHistorial;
  alTerminar: () => void;
}) {
  // Se cuenta contra una hora fija, no desde que se monta el aviso: cerrar y reabrir el detalle
  // vuelve a montarlo, y así la cuenta seguía donde iba en vez de reiniciarse.
  const hasta = fila.deshacerAnulacionHasta ?? 0;
  const calcular = () => Math.max(0, Math.round((hasta - Date.now()) / 1000));
  const [restantes, setRestantes] = useState(calcular);
  const [ocupado, setOcupado] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setRestantes(calcular());
    if (hasta <= Date.now()) return;
    const t = window.setInterval(() => setRestantes(calcular()), 1000);
    return () => window.clearInterval(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [hasta]);

  if (restantes <= 0) return null;

  async function deshacer() {
    setOcupado(true);
    setError(null);
    try {
      await api.post(`/api/v1/anticipos/${fila.id}/anular/deshacer`, {});
      alTerminar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo deshacer.');
      setOcupado(false);
    }
  }

  const minutos = Math.floor(restantes / 60);
  const segundos = String(restantes % 60).padStart(2, '0');
  return (
    <div className="aviso aviso-info deshacer-anulacion" role="status">
      <p>
        <strong>Anticipo anulado.</strong> Puede deshacerlo durante {minutos}:{segundos}.
      </p>
      {error && <p className="mensaje-error">{error}</p>}
      <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={() => void deshacer()}>
        {ocupado ? 'Deshaciendo…' : 'Deshacer anulación'}
      </button>
    </div>
  );
}
