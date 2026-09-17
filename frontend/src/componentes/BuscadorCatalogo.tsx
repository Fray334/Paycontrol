import { useEffect, useId, useRef, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { ResultadoBusqueda } from '../api/tipos';

/**
 * Selector con busqueda sobre un catalogo del servidor.
 *
 * Reemplaza al `datalist` nativo, que solo mostraba los resultados ya descargados y no
 * permitia saber cuantos quedaban fuera: un catalogo de mil clientes recortado a veinte
 * parece un catalogo incompleto.
 *
 * El filtrado ocurre en PostgreSQL. La lista completa nunca se descarga, asi que el coste no
 * crece con el tamano del catalogo: es el mismo con cuatrocientos beneficiarios que con
 * cuarenta mil.
 */

interface Props<T> {
  /** Ruta del endpoint, sin los parametros de busqueda. */
  ruta: string;
  valor: string;
  alCambiar: (valor: string, elemento: T | null) => void;
  /** Texto que se muestra y con el que se compara cada elemento. */
  textoDe: (elemento: T) => string;
  /** Linea secundaria opcional, por ejemplo el RUC. */
  detalleDe?: (elemento: T) => string | null;
  marcador?: string;
  deshabilitado?: boolean;
  /** Exige que el valor corresponda a un elemento del catalogo. */
  soloDelCatalogo?: boolean;
}

const RETARDO_MS = 250;
const MAXIMO_VISIBLE = 50;

export function BuscadorCatalogo<T>({
  ruta,
  valor,
  alCambiar,
  textoDe,
  detalleDe,
  marcador,
  deshabilitado,
  soloDelCatalogo = true,
}: Props<T>) {
  const [texto, setTexto] = useState(valor);
  const [resultados, setResultados] = useState<T[]>([]);
  const [total, setTotal] = useState(0);
  const [abierto, setAbierto] = useState(false);
  const [buscando, setBuscando] = useState(false);
  const [fallo, setFallo] = useState<string | null>(null);
  const [resaltado, setResaltado] = useState(-1);
  // Se incrementa al enfocar el campo o al volver a la pestaña. Quien no encuentra un cliente
  // sale a registrarlo y vuelve: sin esto el campo seguía mostrando la consulta de antes y había
  // que recargar la página para ver el valor recién dado de alta.
  const [recarga, setRecarga] = useState(0);

  const contenedor = useRef<HTMLDivElement>(null);
  const idLista = useId();

  useEffect(() => setTexto(valor), [valor]);

  useEffect(() => {
    if (!abierto && recarga === 0) return;
    const control = new AbortController();
    setBuscando(true);

    const temporizador = setTimeout(() => {
      const separador = ruta.includes('?') ? '&' : '?';
      api
        .get<ResultadoBusqueda<T>>(
          `${ruta}${separador}q=${encodeURIComponent(texto)}&limite=${MAXIMO_VISIBLE}`,
          control.signal,
        )
        .then((r) => {
          setResultados(r.items);
          setTotal(r.total);
          setFallo(null);
        })
        .catch((e) => {
          if ((e as Error).name === 'AbortError') return;
          // Silenciar esto hacia que un fallo de red o de sesion se viese como un catalogo
          // vacio, que es justo la conclusion equivocada.
          setResultados([]);
          setTotal(0);
          setFallo(
            e instanceof ErrorApi && e.esSesionInvalida
              ? 'Su sesión expiró. Vuelva a iniciar sesión.'
              : 'No se pudo consultar el catálogo.',
          );
        })
        .finally(() => setBuscando(false));
    }, RETARDO_MS);

    return () => {
      clearTimeout(temporizador);
      control.abort();
    };
  }, [texto, abierto, ruta, recarga]);

  useEffect(() => {
    const alVolver = () => {
      if (document.visibilityState === 'visible') setRecarga((n) => n + 1);
    };
    window.addEventListener('focus', alVolver);
    document.addEventListener('visibilitychange', alVolver);
    return () => {
      window.removeEventListener('focus', alVolver);
      document.removeEventListener('visibilitychange', alVolver);
    };
  }, []);

  // Cerrar al pulsar fuera.
  useEffect(() => {
    function alPulsarFuera(evento: MouseEvent) {
      if (contenedor.current && !contenedor.current.contains(evento.target as Node)) {
        setAbierto(false);
      }
    }
    document.addEventListener('mousedown', alPulsarFuera);
    return () => document.removeEventListener('mousedown', alPulsarFuera);
  }, []);

  function elegir(elemento: T) {
    const etiqueta = textoDe(elemento);
    setTexto(etiqueta);
    alCambiar(etiqueta, elemento);
    setAbierto(false);
    setResaltado(-1);
  }

  function alTeclear(evento: React.KeyboardEvent) {
    if (!abierto) return;
    if (evento.key === 'ArrowDown') {
      evento.preventDefault();
      setResaltado((r) => Math.min(r + 1, resultados.length - 1));
    } else if (evento.key === 'ArrowUp') {
      evento.preventDefault();
      setResaltado((r) => Math.max(r - 1, 0));
    } else if (evento.key === 'Enter' && resaltado >= 0) {
      evento.preventDefault();
      const elegido = resultados[resaltado];
      if (elegido) elegir(elegido);
    } else if (evento.key === 'Escape') {
      setAbierto(false);
    }
  }

  const coincideExacto = resultados.some(
    (r) => textoDe(r).toLowerCase() === texto.trim().toLowerCase(),
  );
  const avisoSinCoincidencia = soloDelCatalogo && texto.trim() !== '' && !coincideExacto && !abierto;

  return (
    <div className="buscador" ref={contenedor}>
      <input
        value={texto}
        onChange={(e) => {
          setTexto(e.target.value);
          setAbierto(true);
          setResaltado(-1);
          // Mientras no coincida con un elemento, el valor seleccionado deja de ser valido.
          alCambiar(e.target.value, null);
        }}
        onFocus={() => {
          setAbierto(true);
          setRecarga((n) => n + 1);
        }}
        onKeyDown={alTeclear}
        placeholder={marcador ?? 'Escriba para buscar…'}
        disabled={deshabilitado}
        autoComplete="off"
        role="combobox"
        aria-expanded={abierto}
        aria-controls={idLista}
        aria-autocomplete="list"
      />

      {abierto && (
        <div className="buscador-lista" id={idLista} role="listbox">
          {buscando && resultados.length === 0 && (
            <div className="buscador-vacio">Buscando…</div>
          )}
          {fallo && <div className="buscador-error">{fallo}</div>}
          {!buscando && !fallo && resultados.length === 0 && (
            <div className="buscador-vacio">Sin coincidencias</div>
          )}
          {resultados.map((r, indice) => {
            const etiqueta = textoDe(r);
            // Comprobacion explicita en lugar de `detalleDe?.(r)`: el ofuscador de produccion
            // convierte la llamada opcional en una llamada incondicional, asi que en el bundle
            // —no en desarrollo— cualquier uso sin `detalleDe` reventaba con "no es una funcion".
            const detalle = detalleDe ? detalleDe(r) : null;
            return (
              <button
                type="button"
                key={`${etiqueta}-${indice}`}
                role="option"
                aria-selected={indice === resaltado}
                className={`buscador-opcion${indice === resaltado ? ' resaltada' : ''}`}
                onMouseEnter={() => setResaltado(indice)}
                onClick={() => elegir(r)}
              >
                <span className="buscador-etiqueta">{etiqueta}</span>
                {detalle && <span className="buscador-detalle">{detalle}</span>}
              </button>
            );
          })}
          {total > resultados.length && (
            <div className="buscador-pie">
              Mostrando {resultados.length} de {total}. Escriba para afinar la búsqueda.
            </div>
          )}
        </div>
      )}

      {avisoSinCoincidencia && (
        <span className="mensaje-error">Debe elegir un valor de la lista</span>
      )}
    </div>
  );
}
