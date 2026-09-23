import { useCallback, useEffect, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { SerieTablero, TableroPendientes } from '../api/tipos';

/**
 * Tablero de pendientes por rendir, para jefaturas.
 *
 * Una barra por persona, en dos tramos que sumados dan lo pendiente por cerrar:
 *  - Pendiente de factura: pagado y sin rendir, o devuelto. Depende de esa persona y bloquea.
 *  - Enviado a costos: ya rindió; falta que las áreas cierren. No depende de ella.
 *
 * Así se ve de un golpe a quién hay que llamar (tramo oscuro largo) y dónde el atasco está en la
 * validación (tramo claro largo). Lo que tiene el pago por confirmar se indica aparte: aún no es
 * exigible.
 *
 * Cuenta con la misma regla que el bloqueo, en el servidor. Las barras son CSS, sin librería de
 * gráficos, y los importes no se suman entre monedas.
 */
export function Tablero() {
  const [datos, setDatos] = useState<TableroPendientes | null>(null);
  const [agrupacion, setAgrupacion] = useState<'EJECUTIVO' | 'REGISTRADOR'>('EJECUTIVO');
  const [error, setError] = useState<string | null>(null);
  const [cargando, setCargando] = useState(true);

  const consultar = useCallback(async () => {
    setCargando(true);
    try {
      setDatos(await api.get<TableroPendientes>(`/api/v1/tablero/pendientes?agrupacion=${agrupacion}`));
      setError(null);
    } catch (e) {
      setError(e instanceof ErrorApi ? e.message : 'No se pudo cargar el tablero.');
    } finally {
      setCargando(false);
    }
  }, [agrupacion]);

  useEffect(() => {
    void consultar();
  }, [consultar]);

  const dominante = datos ? monedaDominante(datos.pendienteFactura, datos.enviadoCostos) : 'US$';
  const maximo = datos
    ? Math.max(
        ...datos.filas.map((f) => monto(f.pendienteFactura, dominante) + monto(f.enviadoCostos, dominante)),
        1,
      )
    : 1;

  return (
    <section className="tablero">
      <header className="barra-acciones">
        <div>
          <h2>Pendientes por rendir</h2>
          <p className="texto-ayuda">
            Anticipos aprobados, enviados a contabilidad y pagados que aún no se han cerrado. El
            tramo oscuro es lo que falta rendir; el claro, lo ya rendido que espera validación.
          </p>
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
            <Cifra etiqueta="Pendiente de factura" serie={datos.pendienteFactura} clase="cifra-factura" />
            <Cifra etiqueta="Enviado a costos" serie={datos.enviadoCostos} clase="cifra-costos" />
            <Cifra etiqueta="Pago por confirmar" serie={datos.pagoPorConfirmar} clase="cifra-confirmar" />
          </div>

          <div className="leyenda-tablero" aria-hidden="true">
            <span><i className="muestra muestra-factura" /> Pendiente de factura</span>
            <span><i className="muestra muestra-costos" /> Enviado a costos</span>
          </div>

          {datos.areas.length > 0 && <p className="texto-ayuda">Ámbito: {datos.areas.join(', ')}.</p>}

          {datos.filas.length === 0 && !cargando && (
            <p className="texto-ayuda">No hay nada pendiente por cerrar.</p>
          )}

          <ol className="grafico-barras">
            {datos.filas.map((f, i) => {
              const factura = monto(f.pendienteFactura, dominante);
              const costos = monto(f.enviadoCostos, dominante);
              const total = factura + costos;
              return (
                <li key={f.persona} className="barra-fila">
                  <div className="barra-cabecera">
                    <span className="barra-puesto">{i + 1}</span>
                    <span className="barra-persona" title={f.persona}>
                      {f.persona}
                    </span>
                    <span className="barra-valor">{importe(dominante, total)}</span>
                  </div>
                  <div className="barra-pista" title={`${importe(dominante, factura)} por rendir · ${importe(dominante, costos)} en costos`}>
                    {factura > 0 && (
                      <div className="barra-tramo barra-factura" style={{ width: `${(factura / maximo) * 100}%` }} />
                    )}
                    {costos > 0 && (
                      <div className="barra-tramo barra-costos" style={{ width: `${(costos / maximo) * 100}%` }} />
                    )}
                  </div>
                  <div className="barra-pie texto-ayuda">{detalle(f, dominante, datos.diasGracia)}</div>
                </li>
              );
            })}
          </ol>

          <p className="texto-ayuda">
            Calculado el{' '}
            {new Date(datos.calculadoEn).toLocaleString('es-PE', { dateStyle: 'medium', timeStyle: 'short' })}.
            Las barras comparan {dominante}; las demás monedas se indican aparte porque sumarlas no
            significaría nada.
          </p>
        </>
      )}
    </section>
  );
}

function Cifra({ etiqueta, serie, clase }: { etiqueta: string; serie: SerieTablero; clase: string }) {
  const monedas = Object.entries(serie.montos);
  return (
    <div className={`cifra-destacada ${clase}`}>
      <span className="cifra-etiqueta">{etiqueta}</span>
      <strong>{serie.anticipos.toLocaleString('es-PE')}</strong>
      <span className="texto-ayuda">
        {monedas.length === 0 ? 'sin importe' : monedas.map(([m, v]) => importe(m, v)).join(' · ')}
      </span>
    </div>
  );
}

/** Una línea bajo cada barra: lo que no cabe en la barra, en lenguaje llano. */
function detalle(f: TableroPendientes['filas'][number], dominante: string, gracia: number): string {
  const partes: string[] = [];
  if (f.pendienteFactura.anticipos > 0) {
    partes.push(`${f.pendienteFactura.anticipos} por rendir`);
    if (f.vencidos > 0) partes.push(`${f.vencidos} vencidos (+${gracia} días)`);
  }
  if (f.enviadoCostos.anticipos > 0) partes.push(`${f.enviadoCostos.anticipos} en costos`);
  if (f.pagoPorConfirmar.anticipos > 0) partes.push(`${f.pagoPorConfirmar.anticipos} con pago por confirmar`);
  const otras = new Set([...Object.keys(f.pendienteFactura.montos), ...Object.keys(f.enviadoCostos.montos)]);
  otras.delete(dominante);
  for (const m of otras) {
    partes.push(importe(m, monto(f.pendienteFactura, m) + monto(f.enviadoCostos, m)));
  }
  if (f.pendienteFactura.anticipos > 0) partes.push(`el más antiguo, ${f.diasMasAntiguo} días`);
  return partes.join(' · ');
}

function monto(s: SerieTablero, moneda: string): number {
  return s.montos[moneda] ?? 0;
}

function monedaDominante(a: SerieTablero, b: SerieTablero): string {
  const total: Record<string, number> = { ...a.montos };
  for (const [m, v] of Object.entries(b.montos)) total[m] = (total[m] ?? 0) + v;
  return Object.entries(total).sort((x, y) => y[1] - x[1])[0]?.[0] ?? 'US$';
}

function importe(moneda: string, valor: number): string {
  return `${moneda} ${Math.round(valor).toLocaleString('es-PE')}`;
}
