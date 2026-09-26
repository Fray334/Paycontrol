import { useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import { ErrorTurnstile, obtenerTokenTurnstile } from '../api/turnstile';
import type { FilaHistorial } from '../api/tipos';
import { ZonaArchivos } from './ZonaArchivos';

/**
 * Envío a Costos, a mano, de un anticipo directo (docs/specs/anticipo-directo.md).
 *
 * Solo aparece cuando contabilidad ya generó el PDF: en ese momento la sincronización lo envía
 * sola, y esto es para no esperarla o para añadir algo. El comentario es obligatorio —Costos
 * recibe un expediente que no pasó por la rendición habitual— y los archivos, opcionales: otra
 * factura o la constancia de pago.
 */
export function EnviarACostos({
  fila,
  alTerminar,
  alCancelar,
}: {
  fila: FilaHistorial;
  alTerminar: (mensaje?: string) => void;
  alCancelar: () => void;
}) {
  const [comentario, setComentario] = useState('');
  const [archivos, setArchivos] = useState<File[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [errorComentario, setErrorComentario] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);

  async function enviar() {
    if (comentario.trim().length < 5) {
      setErrorComentario('Escriba un comentario para Costos (al menos 5 caracteres)');
      return;
    }
    setErrorComentario(null);
    setOcupado(true);
    setError(null);
    try {
      const formulario = new FormData();
      formulario.append('comentario', comentario.trim());
      for (const f of archivos) formulario.append('archivos', f);
      const token = await obtenerTokenTurnstile();
      await api.subir(`/api/v1/anticipos/${fila.id}/enviar-costos`, formulario, token);
      alTerminar('Enviado a Costos. Aparecerá en su bandeja.');
    } catch (e) {
      setError(
        e instanceof ErrorApi || e instanceof ErrorTurnstile ? e.message : 'No se pudo enviar a Costos.',
      );
    } finally {
      setOcupado(false);
    }
  }

  return (
    <section className="rendicion">
      <h4>Enviar {fila.codigoAnticipo ?? `#${fila.id}`} a Costos</h4>
      <p className="texto-ayuda">
        Anticipo directo: la factura ya está adjunta desde la solicitud. Contabilidad generó el PDF,
        así que puede enviarlo ya; si no, se enviará solo en la próxima sincronización.
      </p>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      <div className={`campo campo-comentario${errorComentario ? ' con-error' : ''}`}>
        <label htmlFor={`ec-${fila.id}`}>Comentario para Costos</label>
        <textarea
          id={`ec-${fila.id}`}
          rows={3}
          maxLength={1000}
          value={comentario}
          disabled={ocupado}
          onChange={(e) => setComentario(e.target.value)}
          placeholder="Por ejemplo: se adjunta la constancia de pago del proveedor."
        />
        {errorComentario && <p className="mensaje-error">{errorComentario}</p>}
      </div>
      <p className="etiqueta-opcional">
        Archivos <span className="texto-ayuda">(opcional: otra factura o la constancia de pago)</span>
      </p>
      <ZonaArchivos
        archivos={archivos}
        alCambiar={setArchivos}
        extensiones={['.pdf', '.zip', '.jpg', '.jpeg', '.png']}
        descripcion="los archivos (PDF, imagen o .zip)"
        deshabilitado={ocupado}
      />
      <div className="acciones">
        <button type="button" className="boton boton-primario" disabled={ocupado} onClick={() => void enviar()}>
          {ocupado ? 'Enviando…' : 'Enviar a Costos'}
        </button>
        <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={alCancelar}>
          Cancelar
        </button>
      </div>
    </section>
  );
}
