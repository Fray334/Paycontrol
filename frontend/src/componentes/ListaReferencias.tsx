import { useEffect, useRef } from 'react';

/**
 * Varios BL o BK, uno por casilla.
 *
 * SharePoint guarda un solo texto, así que al enviar se unen con " - ", que es el separador que
 * el backend reconoce con más seguridad. Pedir que la persona los concatene a mano producía de
 * todo: espacios, barras, guiones pegados. Aquí no tiene que pensar en el formato.
 *
 * Pegar una lista ("A - B", "A B", "A, B") la reparte en casillas. No se parte por un guion o
 * una barra sin espacios porque pueden ser parte del propio documento (074-45871685).
 */

const SEPARADOR_PEGADO = /\s+-\s+|[\s,;]+/;

export function unirReferencias(valores: string[]): string {
  return valores
    .map((v) => v.trim())
    .filter(Boolean)
    .join(' - ');
}

export function ListaReferencias({
  etiqueta,
  valores,
  alCambiar,
  deshabilitado,
  maximo = 255,
}: {
  etiqueta: string;
  valores: string[];
  alCambiar: (valores: string[]) => void;
  deshabilitado?: boolean;
  maximo?: number;
}) {
  const casillas = useRef<(HTMLInputElement | null)[]>([]);
  const enfocar = useRef<number | null>(null);

  // Tras añadir una casilla el foco va a ella: quien añade un BL es para escribirlo.
  useEffect(() => {
    if (enfocar.current == null) return;
    const casilla = casillas.current[enfocar.current];
    if (casilla) casilla.focus();
    enfocar.current = null;
  });

  function cambiar(indice: number, valor: string) {
    const copia = [...valores];
    copia[indice] = valor;
    alCambiar(copia);
  }

  function quitar(indice: number) {
    const copia = valores.filter((_, i) => i !== indice);
    alCambiar(copia.length > 0 ? copia : ['']);
  }

  function agregar() {
    enfocar.current = valores.length;
    alCambiar([...valores, '']);
  }

  function pegar(indice: number, evento: React.ClipboardEvent<HTMLInputElement>) {
    const partes = evento.clipboardData
      .getData('text')
      .split(SEPARADOR_PEGADO)
      .map((p) => p.trim())
      .filter(Boolean);
    if (partes.length < 2) return;
    evento.preventDefault();
    const previo = (valores[indice] ?? '').trim();
    const copia = [...valores];
    copia.splice(indice, 1, ...(previo ? [previo, ...partes] : partes));
    alCambiar(copia);
  }

  const ultimaVacia = (valores[valores.length - 1] ?? '').trim() === '';
  const largo = unirReferencias(valores).length;

  return (
    <div className="lista-referencias">
      {valores.map((valor, i) => (
        <div key={i} className="fila-referencia">
          <input
            ref={(el) => {
              casillas.current[i] = el;
            }}
            value={valor}
            onChange={(e) => cambiar(i, e.target.value)}
            onPaste={(e) => pegar(i, e)}
            onKeyDown={(e) => {
              // Enter añade otra casilla en lugar de enviar el formulario a medias.
              if (e.key === 'Enter') {
                e.preventDefault();
                if (valor.trim() !== '' && i === valores.length - 1) agregar();
              }
            }}
            disabled={deshabilitado}
            maxLength={maximo}
            aria-label={`${etiqueta} ${i + 1}`}
            placeholder={i === 0 ? `${etiqueta}` : `Otro ${etiqueta}`}
          />
          {valores.length > 1 && (
            <button
              type="button"
              className="boton boton-texto quitar-referencia"
              onClick={() => quitar(i)}
              disabled={deshabilitado}
              aria-label={`Quitar ${etiqueta} ${i + 1}`}
              title="Quitar"
            >
              ×
            </button>
          )}
        </div>
      ))}
      <div className="pie-referencias">
        <button
          type="button"
          className="boton boton-texto"
          onClick={agregar}
          disabled={deshabilitado || ultimaVacia}
        >
          + Añadir otro {etiqueta}
        </button>
        {largo > maximo * 0.8 && (
          <span className={largo > maximo ? 'mensaje-error' : 'texto-ayuda'}>
            {largo}/{maximo} caracteres
          </span>
        )}
      </div>
    </div>
  );
}
