import type { EstadoExpediente } from './tipos';

/**
 * Nombres legibles del recorrido documental.
 *
 * Viven aquí y no en cada pantalla porque el historial y las tres bandejas muestran los mismos
 * estados: con una copia por pantalla acabarían llamando de forma distinta a lo mismo, que es
 * justo lo que confunde a quien pasa de una a otra.
 */
export const ETIQUETA_ESTADO: Record<string, string> = {
  EN_COSTOS: 'En Costos',
  OBSERVADO_POR_COSTOS: 'Observado por Costos',
  EN_MESA_PARTES: 'En Mesa de Partes',
  OBSERVADO_POR_MESA: 'Observado por Mesa de Partes',
  EN_CONTABILIDAD: 'En Contabilidad',
  OBSERVADO_POR_CONTABILIDAD: 'Observado por Contabilidad',
  CERRADO: 'Rendido a contabilidad',
};

export function etiquetaEstado(estado: EstadoExpediente | string | null): string | null {
  if (!estado) return null;
  return ETIQUETA_ESTADO[estado] ?? estado;
}

/**
 * Un estado observado es el que espera una corrección. Se resalta distinto porque es la única
 * señal de que alguien tiene trabajo pendiente, y perderla entre el resto lo retrasa todo.
 */
export function esObservado(estado: EstadoExpediente | string | null): boolean {
  return typeof estado === 'string' && estado.startsWith('OBSERVADO_');
}
