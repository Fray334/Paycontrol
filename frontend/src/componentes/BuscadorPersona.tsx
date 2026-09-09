import { useEffect, useId, useRef, useState } from 'react';
import { api, ErrorApi } from '../api/cliente';
import type { UsuarioDirectorio } from '../api/tipos';

/**
 * Selector de personas contra el directorio de Entra ID.
 *
 * Consulta el directorio en cada busqueda en lugar de una copia local: es el equivalente al
 * 'Search for users' de Power Automate, y significa que un alta de esta manana ya aparece.
 *
 * Muestra el puesto porque en un inquilino con homonimos el nombre no basta para saber a
 * quien se esta nombrando aprobador, y marca las cuentas deshabilitadas en lugar de
 * ocultarlas: quien busca a alguien que ya ceso necesita ver que ceso, no que no existe.
 */

const RETARDO_MS = 300;
const MINIMO = 2;

export function BuscadorPersona({
  alElegir,
  marcador,
  deshabilitado,
}: {
  alElegir: (persona: UsuarioDirectorio) => void;
  marcador?: string;
  deshabilitado?: boolean;
}) {
  const [texto, setTexto] = useState('');
  const [resultados, setResultados] = useState<UsuarioDirectorio[]>([]);
  const [abierto, setAbierto] = useState(false);
  const [buscando, setBuscando] = useState(false);
  const [fallo, setFallo] = useState<string | null>(null);
  const [resaltado, setResaltado] = useState(-1);

  const contenedor = useRef<HTMLDivElement>(null);
  const idLista = useId();

  useEffect(() => {
    if (!abierto || texto.trim().length < MINIMO) {
      setResultados([]);
      return;
    }
    const control = new AbortController();
    setBuscando(true);

    const temporizador = setTimeout(() => {
      api
        .get<UsuarioDirectorio[]>(
          `/api/v1/admin/usuarios/buscar?nombre=${encodeURIComponent(texto.trim())}`,
          control.signal,
        )
        .then((r) => {
          setResultados(r);
          setFallo(null);
        })
        .catch((e) => {
          if ((e as Error).name === 'AbortError') return;
          setResultados([]);
          // El fallo mas probable aqui no es de red sino de permisos: consultar el directorio
          // exige User.Read.All. Decirlo ahorra buscar el problema donde no esta.
          setFallo(
            e instanceof ErrorApi && (e.estado === 403 || e.estado === 400)
              ? 'El directorio rechazó la consulta. Suele faltar el permiso User.Read.All en Graph.'
              : 'No se pudo consultar el directorio.',
          );
        })
        .finally(() => {
          if (!control.signal.aborted) setBuscando(false);
        });
    }, RETARDO_MS);

    return () => {
      clearTimeout(temporizador);
      control.abort();
    };
  }, [texto, abierto]);

  useEffect(() => {
    function alPulsarFuera(evento: MouseEvent) {
      if (contenedor.current && !contenedor.current.contains(evento.target as Node)) {
        setAbierto(false);
      }
    }
    document.addEventListener('mousedown', alPulsarFuera);
    return () => document.removeEventListener('mousedown', alPulsarFuera);
  }, []);

  function elegir(persona: UsuarioDirectorio) {
    alElegir(persona);
    setTexto('');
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

  return (
    <div className="buscador" ref={contenedor}>
      <input
        value={texto}
        onChange={(e) => {
          setTexto(e.target.value);
          setAbierto(true);
          setResaltado(-1);
        }}
        onFocus={() => setAbierto(true)}
        onKeyDown={alTeclear}
        placeholder={marcador ?? 'Escriba un nombre…'}
        disabled={deshabilitado}
        autoComplete="off"
        role="combobox"
        aria-expanded={abierto}
        aria-controls={idLista}
        aria-autocomplete="list"
      />

      {abierto && (
        <div className="buscador-lista" id={idLista} role="listbox">
          {texto.trim().length < MINIMO && (
            <div className="buscador-vacio">Escriba al menos {MINIMO} letras del nombre.</div>
          )}
          {fallo && <div className="buscador-error">{fallo}</div>}
          {buscando && resultados.length === 0 && texto.trim().length >= MINIMO && !fallo && (
            <div className="buscador-vacio">Buscando en el directorio…</div>
          )}
          {!buscando && !fallo && resultados.length === 0 && texto.trim().length >= MINIMO && (
            <div className="buscador-vacio">Nadie con ese nombre en la empresa.</div>
          )}

          {resultados.map((p, indice) => (
            <button
              type="button"
              key={p.id}
              role="option"
              aria-selected={indice === resaltado}
              className={`buscador-opcion${indice === resaltado ? ' resaltada' : ''}`}
              onMouseEnter={() => setResaltado(indice)}
              onClick={() => elegir(p)}
            >
              <span className="buscador-etiqueta">
                {p.nombre ?? p.direccion}
                {!p.habilitado && <span className="chip chip-anulado etiqueta-cese">Cesado</span>}
              </span>
              <span className="buscador-detalle">
                {[p.direccion, p.puesto].filter(Boolean).join(' · ')}
              </span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
