import { useEffect, useState } from 'react';
import { api } from '../api/cliente';
import type { MisAvisos } from '../api/tipos';

/**
 * Aviso al entrar: lo que la persona tiene por rendir y los pagos que le toca confirmar.
 *
 * Solo aparece si hay algo, y dice cuánto en una línea: un banner que sale siempre, aunque esté
 * todo al día, se deja de mirar a la segunda vez.
 */
export function AvisoPendientes({ alIrAHistorial }: { alIrAHistorial: () => void }) {
  const [datos, setDatos] = useState<MisAvisos | null>(null);

  useEffect(() => {
    const control = new AbortController();
    api
      .get<MisAvisos>('/api/v1/avisos/mios', control.signal)
      .then(setDatos)
      // Un fallo aquí no debe impedir usar la aplicación: el aviso es una ayuda, no un requisito.
      .catch(() => undefined);
    return () => control.abort();
  }, []);

  if (!datos || (datos.porRendir === 0 && datos.porConfirmar === 0)) return null;

  const partes: string[] = [];
  if (datos.porRendir > 0) {
    let texto = `${datos.porRendir} ${datos.porRendir === 1 ? 'anticipo' : 'anticipos'} por rendir`;
    const detalle: string[] = [];
    if (datos.vencidos > 0) detalle.push(`${datos.vencidos} vencidos`);
    if (datos.porVencer > 0) detalle.push(`${datos.porVencer} vencen en menos de 3 días`);
    if (detalle.length > 0) texto += ` (${detalle.join(', ')})`;
    partes.push(texto);
  }
  if (datos.porConfirmar > 0) {
    partes.push(`${datos.porConfirmar} ${datos.porConfirmar === 1 ? 'pago' : 'pagos'} por confirmar`);
  }

  const urgente = datos.vencidos > 0 || datos.porVencer > 0;

  return (
    <div className={`aviso ${urgente ? 'aviso-bloqueo' : 'aviso-info'} aviso-pendientes`} role="status">
      <span>
        Tiene {partes.join(' y ')}. Un anticipo sin rendir pasados {datos.diasGracia} días impide registrar
        solicitudes nuevas.
      </span>
      <button type="button" className="boton boton-secundario" onClick={alIrAHistorial}>
        Ir a Historial y rendición
      </button>
    </div>
  );
}
