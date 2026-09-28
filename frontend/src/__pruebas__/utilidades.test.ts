import { describe, expect, it, vi } from 'vitest';
import { ajustarReloj, desfaseDelEquipo, segundosParaElSiguiente } from '../auth/codigosUsados';
import { esObservado, etiquetaEstado } from '../api/expediente';
import { unirReferencias } from '../componentes/ListaReferencias';
import { problemasDeContrasena } from '../auth/contrasena';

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

describe('contraseña nueva (F6)', () => {
  it('pide al menos 10 caracteres con letras y números', () => {
    expect(problemasDeContrasena('Aduanas2026')).toEqual([]);
    expect(problemasDeContrasena('corta1')).toContain('al menos 10 caracteres');
    expect(problemasDeContrasena('solamenteletras')).toEqual(['algún número']);
    expect(problemasDeContrasena('1234567890')).toEqual(['alguna letra']);
  });
});

describe('contador del código TOTP', () => {
  it('cuenta con la hora del servidor aunque el equipo vaya atrasado', async () => {
    // Equipo 7 s atrasado, como el de pruebas el 28/09/2026: el servidor dice :37, el equipo :30.
    const servidor = Date.UTC(2026, 8, 28, 10, 0, 37);
    vi.useFakeTimers();
    vi.setSystemTime(servidor - 7000);
    vi.stubGlobal('fetch', async () => new Response(JSON.stringify({ ahora: servidor })));
    await ajustarReloj();
    expect(desfaseDelEquipo()).toBe(-7);
    // En el servidor van 37 s del minuto: el código cambia a los 60, faltan 23 (no 30).
    expect(segundosParaElSiguiente()).toBe(23);
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });
});

describe('referencias BL/BK del formulario', () => {
  it('une las casillas con « - », sin vacíos ni espacios sobrantes', () => {
    expect(unirReferencias([' MEDU1234567 ', '', 'HLCU7654321'])).toBe('MEDU1234567 - HLCU7654321');
    expect(unirReferencias(['', '  '])).toBe('');
  });
});
