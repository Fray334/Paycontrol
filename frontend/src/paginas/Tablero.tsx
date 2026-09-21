import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { TableroPendientes } from '../api/tipos';

/**
 * Tablero de pendientes por rendir, para jefaturas.
 *
 * Responde a una sola pregunta —quién debe facturas y por cuánto— y por eso no tiene filtros ni
 * series de tiempo: quien lo abre necesita verlo en tres segundos, y el detalle ya vive en
 * Historial.
 *
 * Las barras se dibujan con CSS y no con una librería de gráficos. Una dependencia de 300 kB
 * para pintar treinta barras horizontales no se paga sola, y así el tablero se imprime y se lee
 * en un móvil sin depender de un lienzo que no escala.
 *
 * Los importes no se suman entre monedas: hay soles y dólares en la misma lista, y un total
 * mezclado no significaría nada. La barra mide la moneda dominante y el resto se muestra al lado.
 */
export function Tablero() {
  const [datos, setDatos] = useState<TableroPendientes | null>(null);
  const [agrupacion, setAgrupacion] = useState<'EJECUTIVO' | 'REGISTRADOR'>('EJECUTIVO');
  const [ambito, setAmbito] = useState<'TODO' | 'BLOQUEANTE'>('TODO');
  const [error, setError] = useState<string | null>(null);
  const [cargando, setCargando] = useState(true);

  const consultar = useCallback(async () => {
    setCargando(true);
    try {
      setDatos(
        await api.get<TableroPendientes>(
          `/api/v1/tablero/pendientes?agrupacion=${agrupacion}&ambito=${ambito}`,
        ),
      );
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar el tablero.');
    } finally {
      setCargando(false);
    }
  }, [agrupacion, ambito]);

  useEffect(() => {
    void consultar();
  }, [consultar]);

  const monedas = datos ? Object.keys(datos.totalPorMoneda) : [];
  const dominante = monedas.length > 0 ? monedaDominante(datos!.totalPorMoneda) : 'US$';
  const maximo = datos
    ? Math.max(...datos.filas.map((f) => f.montos[dominante] ?? 0), 1)
    : 1;

  return (
    <section className="tablero">
      <header className="barra-acciones">
        <div>
          <h2>Pendientes por rendir</h2>
          <p className="texto-ayuda">
            Anticipos pagados que siguen sin factura, pasados los {datos?.diasGracia ?? 15} días de
            gracia.{' '}
            {ambito === 'TODO'
              ? 'Incluye la deuda anterior a la fecha de corte, que no bloquea pero sigue debiéndose.'
              : `Solo lo que impide pedir nuevos anticipos: registrado desde el ${datos?.fechaCorte ?? '—'}.`}
          </p>
        </div>
        <div className="conmutador" role="group" aria-label="Qué se cuenta">
          <button
            type="button"
            className={`boton ${ambito === 'TODO' ? 'boton-primario' : 'boton-secundario'}`}
            onClick={() => setAmbito('TODO')}
          >
            Todo lo pendiente
          </button>
          <button
            type="button"
            className={`boton ${ambito === 'BLOQUEANTE' ? 'boton-primario' : 'boton-secundario'}`}
            onClick={() => setAmbito('BLOQUEANTE')}
          >
            Solo lo que bloquea
          </button>
        </div>
        <div className="conmutador" role="group" aria-label="Agrupar por">
          <button
            type="button"
            className={`boton ${agrupacion === 'EJECUTIVO' ? 'boton-primario' : 'boton-secundario'}`}
            onClick={() => setAgrupacion('EJECUTIVO')}
          >
            Por ejecutivo
          </button>
          <button
            type="button"
            className={`boton ${agrupacion === 'REGISTRADOR' ? 'boton-primario' : 'boton-secundario'}`}
            onClick={() => setAgrupacion('REGISTRADOR')}
          >
            Por quien registra
          </button>
        </div>
      </header>

      {error && (
        <div className="aviso aviso-error" role="alert">
          {error}
        </div>
      )}

      {datos && (
        <>
          <div className="cifras-tablero">
            {monedas.map((m) => (
              <div key={m} className="cifra-destacada">
                <span className="cifra-etiqueta">Pendiente en {m}</span>
                <strong>{importe(m, datos.totalPorMoneda[m])}</strong>
              </div>
            ))}
            <div className="cifra-destacada">
              <span className="cifra-etiqueta">Anticipos</span>
              <strong>{datos.anticipos.toLocaleString('es-PE')}</strong>
            </div>
            <div className="cifra-destacada">
              <span className="cifra-etiqueta">
                {agrupacion === 'EJECUTIVO' ? 'Ejecutivos' : 'Personas'}
              </span>
              <strong>{datos.personas.toLocaleString('es-PE')}</strong>
            </div>
          </div>

          {datos.areas.length > 0 && (
            <p className="texto-ayuda">Ámbito: {datos.areas.join(', ')}.</p>
          )}

          {datos.filas.length === 0 && !cargando && (
            <p className="texto-ayuda">No hay nada pendiente de rendir. </p>
          )}

          <ol className="grafico-barras">
            {datos.filas.map((f, i) => {
              const valor = f.montos[dominante] ?? 0;
              const ancho = Math.max((valor / maximo) * 100, valor > 0 ? 2 : 0);
              const otras = Object.entries(f.montos).filter(([m]) => m !== dominante);
              return (
                <li key={f.persona} className="barra-fila">
                  <div className="barra-cabecera">
                    <span className="barra-puesto">{i + 1}</span>
                    <span className="barra-persona" title={f.persona}>
                      {f.persona}
                    </span>
                    <span className="barra-valor">{importe(dominante, valor)}</span>
                  </div>
                  <div className="barra-pista">
                    <div
                      className={`barra-relleno${
                        f.diasMasAntiguo > 180
                          ? ' barra-vieja'
                          : f.diasMasAntiguo > 90
                            ? ' barra-atencion'
                            : ''
                      }`}
                      style={{ width: `${ancho}%` }}
                    />
                  </div>
                  <div className="barra-pie texto-ayuda">
                    {f.anticipos} {f.anticipos === 1 ? 'anticipo' : 'anticipos'}
                    {otras.length > 0 && ` · ${otras.map(([m, v]) => importe(m, v)).join(' · ')}`}
                    {` · el más antiguo, ${f.diasMasAntiguo} días`}
                  </div>
                </li>
              );
            })}
          </ol>

          <p className="texto-ayuda">
            Calculado el {new Date(datos.calculadoEn).toLocaleString('es-PE', { dateStyle: 'medium', timeStyle: 'short' })}.
            Las barras comparan {dominante}; las demás monedas se indican aparte porque sumarlas no
            significaría nada.
          </p>
        </>
      )}
    </section>
  );
}

function monedaDominante(totales: Record<string, number>): string {
  return Object.entries(totales).sort((a, b) => b[1] - a[1])[0]?.[0] ?? 'US$';
}

function importe(moneda: string, valor: number | undefined): string {
  if (valor == null) return `${moneda} 0`;
  return `${moneda} ${Math.round(valor).toLocaleString('es-PE')}`;
}
