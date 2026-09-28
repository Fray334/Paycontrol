/**
 * Requisitos que se comprueban antes de enviar la contraseña nueva (F6). Firebase aplica ademas
 * su propia politica; esto evita el viaje de ida y vuelta para lo evidente.
 */
export function problemasDeContrasena(c: string): string[] {
  const problemas: string[] = [];
  if (c.length < 10) problemas.push('al menos 10 caracteres');
  if (!/[A-Za-zÁÉÍÓÚáéíóúÑñ]/.test(c)) problemas.push('alguna letra');
  if (!/\d/.test(c)) problemas.push('algún número');
  return problemas;
}
