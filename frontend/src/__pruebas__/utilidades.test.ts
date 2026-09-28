import { describe, expect, it } from 'vitest';
import { esObservado, etiquetaEstado } from '../api/expediente';
import { unirReferencias } from '../componentes/ListaReferencias';

describe('recorrido del expediente', () => {
  it('nombra cada estado igual en el historial y en las bandejas', () => {
    expect(etiquetaEstado('EN_COSTOS')).toBe('En Costos');
    expect(etiquetaEstado('CERRADO')).toBe('Rendido a contabilidad');
    expect(etiquetaEstado(null)).toBeNull();
    // Un estado nuevo que aún no tenga nombre se ve tal cual, no desaparece.
    expect(etiquetaEstado('ESTADO_NUEVO')).toBe('ESTADO_NUEVO');
  });

  it('reconoce los tres estados observados', () => {
    expect(esObservado('OBSERVADO_POR_COSTOS')).toBe(true);
    expect(esObservado('OBSERVADO_POR_MESA')).toBe(true);
    expect(esObservado('OBSERVADO_POR_CONTABILIDAD')).toBe(true);
    expect(esObservado('EN_COSTOS')).toBe(false);
    expect(esObservado(null)).toBe(false);
  });
});

describe('referencias BL/BK del formulario', () => {
  it('une las casillas con « - », sin vacíos ni espacios sobrantes', () => {
    expect(unirReferencias([' MEDU1234567 ', '', 'HLCU7654321'])).toBe('MEDU1234567 - HLCU7654321');
    expect(unirReferencias(['', '  '])).toBe('');
  });
});
