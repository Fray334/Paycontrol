import { useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { ParticionAnticipo } from '../api/tipos';

/**
 * Trazabilidad del rendido parcial: cada anticipo partido con su importe original, lo que se rindió
 * y el saldo, y cómo terminó ese saldo. Las particiones que quedaron a medias se reintentan aquí.
 */
export function PanelParticiones() {
  const [filas, setFilas] = useState<ParticionAnticipo[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState<number | null>(null);

  async function cargar() {
    try {
      setFilas(await api.get<ParticionAnticipo[]>('/api/v1/admin/particiones'));
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudieron cargar las particiones.');
    }
  }

  useEffect(() => {
    void cargar();
  }, []);

  async function reintentar(id: number) {
    setOcupado(id);
    setAviso(null);
    try {
      await api.post(`/api/v1/admin/particiones/${id}/reintentar`, {});
      setAviso('Reintentado: el original ya tiene su importe y código. Falta rendir su factura desde Historial.');
      await cargar();
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo reintentar.');
    } finally {
      setOcupado(null);
    }
  }

  const importe = (moneda: string | null, valor: number) => `${moneda ?? ''} ${Number(valor).toFixed(2)}`;

  return (
    <div className="tarjeta">
      <h3>Anticipos rendidos en parte</h3>
      <p className="texto-ayuda">
        Cada fila es una partición: el original queda con lo rendido y el saldo pasa a otro elemento.
        Un saldo cerrado sin factura queda «Aplicado».
      </p>
      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}
      {aviso && <div className="aviso aviso-ok">{aviso}</div>}
      {filas && filas.length === 0 && <p className="texto-ayuda">Todavía no se ha partido ningún anticipo.</p>}
      {filas && filas.length > 0 && (
        <div className="contenedor-tabla">
          <table className="tabla-historial">
            <thead>
              <tr>
                <th>Anticipo</th>
                <th>Importe original</th>
                <th>Rendido</th>
                <th>Saldo</th>
                <th>Saldo hoy</th>
                <th>Partido por</th>
                <th>Estado</th>
              </tr>
            </thead>
            <tbody>
              {filas.map((p) => (
                <tr key={p.id}>
                  <td>
                    <strong>{p.raizCodigo}</strong>
                    <div className="texto-ayuda">
                      {p.codigoOriginalDespues} · {p.codigoSaldo}
                    </div>
                  </td>
                  <td>{importe(p.moneda, p.importeAntes)}</td>
                  <td>{importe(p.moneda, p.importeRendido)}</td>
                  <td>{importe(p.moneda, p.importeSaldo)}</td>
                  <td>
                    {p.estadoSaldo ?? '—'}
                    {p.cierreVia && (
                      <div className="texto-ayuda" title={p.cierreMotivo ?? undefined}>
                        Cerrado sin factura ({p.cierreVia.toLowerCase()}) por {p.cerradoPor}
                      </div>
                    )}
                  </td>
                  <td>
                    {p.creadoPor}
                    <div className="texto-ayuda">{new Date(p.creadoEn).toLocaleString('es-PE')}</div>
                  </td>
                  <td>
                    {p.estado === 'COMPLETA' ? (
                      <span className="chip chip-ok">Completa</span>
                    ) : (
                      <>
                        <span className="chip chip-pendiente" title={p.error ?? undefined}>
                          {p.estado === 'ORIGINAL_AJUSTADO' ? 'Falta rendir la factura' : 'Incompleta'}
                        </span>
                        {p.estado === 'SALDO_CREADO' && (
                          <button
                            type="button"
                            className="boton boton-texto"
                            disabled={ocupado != null}
                            onClick={() => void reintentar(p.id)}
                          >
                            {ocupado === p.id ? 'Reintentando…' : 'Reintentar'}
                          </button>
                        )}
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
