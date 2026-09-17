/**
 * Filtro de lista desplegable, compartido por el historial y las bandejas.
 *
 * Vive fuera de las páginas para que las dos pantallas se vean y se comporten igual: quien pasa
 * del historial a una bandeja no debería tener que reaprender cómo se filtra.
 */
export function Desplegable({
  id,
  etiqueta,
  valor,
  opciones,
  alCambiar,
}: {
  id: string;
  etiqueta: string;
  valor: string;
  opciones: string[] | undefined;
  alCambiar: (valor: string) => void;
}) {
  return (
    <div className="campo">
      <label htmlFor={id}>{etiqueta}</label>
      <select id={id} value={valor} onChange={(e) => alCambiar(e.target.value)}>
        <option value="">Todos</option>
        {/* Un valor filtrado que ya no figure entre las opciones se conserva para que el
            desplegable no se vacie solo y descarte el filtro sin avisar. */}
        {valor && !(opciones ?? []).includes(valor) && <option value={valor}>{valor}</option>}
        {(opciones ?? []).map((o) => (
          <option key={o} value={o}>
            {o}
          </option>
        ))}
      </select>
    </div>
  );
}
