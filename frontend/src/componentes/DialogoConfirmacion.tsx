import { useEffect, useRef } from 'react';

/**
 * Confirmación para acciones que no se pueden deshacer.
 *
 * Usa el `<dialog>` del navegador en vez de un `confirm()`: permite mostrar los datos de lo que
 * se va a cerrar —código, importe, beneficiario— para que quien confirma vea sobre qué anticipo
 * está actuando, que es justo lo que un `confirm()` no puede enseñar. El modal captura el foco y
 * se cierra con Escape sin ejecutar nada.
 */
export function DialogoConfirmacion({
  titulo,
  advertencia,
  datos,
  etiquetaConfirmar,
  peligro = false,
  ocupado = false,
  alConfirmar,
  alCancelar,
}: {
  titulo: string;
  advertencia: string;
  datos?: [string, string][];
  etiquetaConfirmar: string;
  peligro?: boolean;
  ocupado?: boolean;
  alConfirmar: () => void;
  alCancelar: () => void;
}) {
  const ref = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    const dialogo = ref.current;
    if (dialogo && !dialogo.open) dialogo.showModal();
  }, []);

  return (
    <dialog
      ref={ref}
      className="dialogo"
      aria-labelledby="dialogo-titulo"
      onCancel={(e) => {
        e.preventDefault();
        if (!ocupado) alCancelar();
      }}
    >
      <h3 id="dialogo-titulo">{titulo}</h3>
      <p className="dialogo-advertencia">{advertencia}</p>

      {datos && datos.length > 0 && (
        <dl className="detalle-anticipo">
          {datos.map(([etiqueta, valor]) => (
            <div key={etiqueta}>
              <dt>{etiqueta}</dt>
              <dd>{valor}</dd>
            </div>
          ))}
        </dl>
      )}

      <div className="acciones">
        <button
          type="button"
          className={`boton ${peligro ? 'boton-peligro-solido' : 'boton-primario'}`}
          disabled={ocupado}
          onClick={alConfirmar}
        >
          {ocupado ? 'Procesando…' : etiquetaConfirmar}
        </button>
        <button type="button" className="boton boton-secundario" disabled={ocupado} onClick={alCancelar}>
          Cancelar
        </button>
      </div>
    </dialog>
  );
}
