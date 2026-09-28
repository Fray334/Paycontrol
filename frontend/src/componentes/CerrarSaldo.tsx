import { useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import { ErrorTurnstile, obtenerTokenTurnstile } from '../api/turnstile';
import { ZonaArchivos } from './ZonaArchivos';

/**
 * Cierre sin factura del saldo de una partición (docs/specs/rendido-parcial.md).
 *
 * Solo existe para saldos: un anticipo original nunca se cierra así. Queda «Aplicado» en
 * SharePoint; el motivo y el documento se guardan solo en PayControl.
 */
export function CerrarSaldo({
  anticipoId,
  codigo,
  alTerminar,
  alCancelar,
}: {
  anticipoId: number;
  codigo: string;
  alTerminar: (mensaje?: string) => void;
  alCancelar: () => void;
}) {
  const [devolucion, setDevolucion] = useState(false);
  const [motivo, setMotivo] = useState('');
  const [archivos, setArchivos] = useState<File[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [errores, setErrores] = useState<Record<string, string>>({});
  const [ocupado, setOcupado] = useState(false);

  async function cerrar() {
    const fallos: Record<string, string> = {};
    if (motivo.trim().length < 5) fallos.motivo = 'Explique el motivo (al menos 5 caracteres)';
    if (devolucion && archivos.length === 0) fallos.archivo = 'Adjunte la constancia de devolución';
    setErrores(fallos);
    if (Object.keys(fallos).length > 0) return;

    setOcupado(true);
    setError(null);
    try {
      const formulario = new FormData();
      formulario.append('motivo', motivo.trim());
      formulario.append('devolucion', String(devolucion));
      if (archivos[0]) formulario.append('archivo', archivos[0]);
      const token = await obtenerTokenTurnstile();
      await api.subir(`/api/v1/anticipos/${anticipoId}/cerrar-saldo`, formulario, token);
      alTerminar(`Saldo ${codigo} cerrado: queda «Aplicado».`);
    } catch (e) {
      if (e instanceof ErrorApi) {
        setError(e.message);
        if (e.campos) setErrores(e.campos);
      } else {
        setError(e instanceof ErrorTurnstile ? e.message : 'No se pudo cerrar el saldo.');
      }
    } finally {
      setOcupado(false);
    }
  }

  return (
    <section className="rendicion">
      <h4>Cerrar el saldo {codigo} sin factura</h4>
      <p className="texto-ayuda">
        Para cuando este saldo no tendrá factura, por ejemplo porque el proveedor devolvió el dinero.
        Queda «Aplicado» en SharePoint; el motivo y el documento se guardan solo en PayControl.
      </p>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      <label className="opcion-casilla">
        <input
          type="checkbox"
          checked={devolucion}
          disabled={ocupado}
          onChange={(e) => setDevolucion(e.target.checked)}
        />
        El proveedor devolvió el saldo (se adjunta la constancia de devolución)
      </label>
      <div className={`campo campo-comentario${errores.motivo ? ' con-error' : ''}`}>
        <label htmlFor={`cs-${anticipoId}`}>Motivo</label>
        <textarea
          id={`cs-${anticipoId}`}
          rows={3}
          maxLength={1000}
          value={motivo}
          disabled={ocupado}
          onChange={(e) => setMotivo(e.target.value)}
          placeholder="Por ejemplo: la naviera devolvió la diferencia por transferencia el 25/09."
        />
        {errores.motivo && <p className="mensaje-error">{errores.motivo}</p>}
      </div>
      <p className="etiqueta-opcional">
        Documento{' '}
        <span className="texto-ayuda">
          ({devolucion ? 'obligatorio: la constancia de devolución' : 'opcional'}; PDF o imagen)
        </span>
      </p>
      <ZonaArchivos
        archivos={archivos}
        alCambiar={(a) => setArchivos(a.slice(-1))}
        extensiones={['.pdf', '.jpg', '.jpeg', '.png']}
        descripcion="el documento"
        maxArchivos={1}
        deshabilitado={ocupado}
      />
      {errores.archivo && <p className="mensaje-error">{errores.archivo}</p>}
      <div className="acciones">
        <button type="button" className="boton boton-primario" disabled={ocupado} onClick={() => void cerrar()}>
          {ocupado ? 'Cerrando…' : 'Cerrar saldo'}
        </button>
        <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={alCancelar}>
          Cancelar
        </button>
      </div>
    </section>
  );
}
