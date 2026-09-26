import { useRef, useState } from 'react';

/**
 * Zona para arrastrar o elegir archivos, con la lista de lo elegido.
 *
 * La usan el anticipo directo (facturas al pedirlo) y el envío a Costos de un directo (otra
 * factura o la constancia). La comprobación de aquí es una comodidad: el servidor vuelve a mirar
 * la firma real de cada archivo, porque la extensión la controla el navegador.
 */
export function ZonaArchivos({
  archivos,
  alCambiar,
  extensiones,
  descripcion,
  ayuda,
  maxArchivos = 10,
  maxBytes = 15 * 1024 * 1024,
  deshabilitado = false,
}: {
  archivos: File[];
  alCambiar: (archivos: File[]) => void;
  /** En minúsculas y con punto: ['.pdf', '.zip']. */
  extensiones: string[];
  descripcion: string;
  ayuda?: string;
  maxArchivos?: number;
  maxBytes?: number;
  deshabilitado?: boolean;
}) {
  const entrada = useRef<HTMLInputElement>(null);
  const [arrastrando, setArrastrando] = useState(false);
  const [error, setError] = useState<string | null>(null);

  function agregar(nuevos: FileList | null) {
    if (!nuevos || deshabilitado) return;
    setError(null);
    const validos: File[] = [];
    for (const f of Array.from(nuevos)) {
      const nombre = f.name.toLowerCase();
      if (!extensiones.some((e) => nombre.endsWith(e))) {
        setError(`«${f.name}» no es ${extensiones.join(', ')}.`);
        continue;
      }
      if (f.size > maxBytes) {
        setError(`«${f.name}» supera los ${Math.round(maxBytes / 1024 / 1024)} MB.`);
        continue;
      }
      validos.push(f);
    }
    const juntos = [...archivos, ...validos.filter((v) => !archivos.some((a) => a.name === v.name && a.size === v.size))];
    if (juntos.length > maxArchivos) {
      setError(`Como máximo ${maxArchivos} archivos.`);
      alCambiar(juntos.slice(0, maxArchivos));
      return;
    }
    alCambiar(juntos);
  }

  return (
    <>
      <div
        className={`zona-soltar${arrastrando ? ' activa' : ''}`}
        onDragOver={(e) => {
          e.preventDefault();
          setArrastrando(true);
        }}
        onDragLeave={() => setArrastrando(false)}
        onDrop={(e) => {
          e.preventDefault();
          setArrastrando(false);
          agregar(e.dataTransfer.files);
        }}
      >
        <p>
          Arrastre aquí {descripcion} o{' '}
          <button
            type="button"
            className="boton boton-texto"
            disabled={deshabilitado}
            onClick={() => entrada.current?.click()}
          >
            elija los archivos
          </button>
        </p>
        {ayuda && <p className="texto-ayuda">{ayuda}</p>}
        <input
          ref={entrada}
          type="file"
          accept={extensiones.join(',')}
          multiple
          hidden
          onChange={(e) => {
            agregar(e.target.files);
            e.target.value = '';
          }}
        />
      </div>
      {error && <p className="mensaje-error">{error}</p>}
      {archivos.length > 0 && (
        <ul className="lista-archivos">
          {archivos.map((f) => (
            <li key={`${f.name}-${f.size}`}>
              <span>{f.name}</span>
              <span className="texto-ayuda">{(f.size / 1024).toFixed(0)} KB</span>
              <button
                type="button"
                className="boton boton-texto"
                disabled={deshabilitado}
                onClick={() => alCambiar(archivos.filter((x) => x !== f))}
              >
                quitar
              </button>
            </li>
          ))}
        </ul>
      )}
    </>
  );
}
