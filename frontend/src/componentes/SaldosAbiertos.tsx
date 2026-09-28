import { useEffect, useState } from 'react';
import { api } from '../api/cliente';
import type { SaldoAbierto } from '../api/tipos';
import { CerrarSaldo } from './CerrarSaldo';

/**
 * Saldos de partición aún abiertos, en la bandeja de Costos (docs/specs/rendido-parcial.md).
 *
 * Un saldo no es un expediente —todavía no se rindió—, así que no aparece en la bandeja; y el
 * Historial solo le enseña a cada uno lo suyo. Aquí Costos los ve todos y puede cerrar sin factura
 * los que no la tendrán. Si no hay ninguno, no se pinta nada.
 */
export function SaldosAbiertos() {
  const [saldos, setSaldos] = useState<SaldoAbierto[]>([]);
  const [cerrando, setCerrando] = useState<SaldoAbierto | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);

  async function cargar() {
    try {
      setSaldos(await api.get<SaldoAbierto[]>('/api/v1/saldos-abiertos'));
    } catch {
      setSaldos([]);
    }
  }

  useEffect(() => {
    void cargar();
  }, []);

  if (saldos.length === 0 && !aviso) return null;

  return (
    <div className="tarjeta saldos-abiertos">
      <h3>Saldos de anticipos rendidos en parte ({saldos.length})</h3>
      <p className="texto-ayuda">
        Pendientes de factura. Si uno no la tendrá —por ejemplo, el proveedor devolvió el dinero— se
        cierra aquí sin factura y queda «Aplicado».
      </p>
      {aviso && <div className="aviso aviso-ok">{aviso}</div>}
      <ul className="lista-simple">
        {saldos.map((s) => (
          <li key={s.spId}>
            <strong>{s.codigo ?? `#${s.spId}`}</strong>
            <span>{s.razonSocial ?? '—'}</span>
            <span>{s.importe == null ? '—' : `${s.moneda ?? ''} ${Number(s.importe).toFixed(2)}`}</span>
            <span className="texto-ayuda">
              Saldo de {s.codigoOriginal} · {s.solicitante ?? s.emailUsuario ?? '—'}
            </span>
            <button type="button" className="boton boton-texto" onClick={() => setCerrando(s)}>
              Cerrar sin factura
            </button>
          </li>
        ))}
      </ul>
      {cerrando && (
        <CerrarSaldo
          anticipoId={cerrando.spId}
          codigo={cerrando.codigo ?? `#${cerrando.spId}`}
          alTerminar={(mensaje) => {
            setAviso(mensaje ?? null);
            setCerrando(null);
            void cargar();
          }}
          alCancelar={() => setCerrando(null)}
        />
      )}
    </div>
  );
}
