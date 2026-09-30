import { defineConfig, devices } from '@playwright/test';
import { existsSync, readFileSync } from 'node:fs';

// Credenciales de la cuenta de prueba en e2e/.env (no se versiona). Ver e2e/README.md.
if (existsSync(new URL('./.env', import.meta.url))) {
  for (const linea of readFileSync(new URL('./.env', import.meta.url), 'utf8').split(/\r?\n/)) {
    const m = /^\s*([A-Z0-9_]+)\s*=\s*(.*)\s*$/.exec(linea);
    if (m && process.env[m[1]] === undefined) process.env[m[1]] = m[2];
  }
}

// Modo asistido, para produccion: Chrome se ve en pantalla y, si Cloudflare pone la casilla del
// captcha, la marca la persona que corre la prueba. Hay tiempo de sobra para hacerlo.
const ASISTIDO = process.env.E2E_ASISTIDO === '1';

export default defineConfig({
  testDir: './pruebas',
  // Un solo trabajador: la cuenta de prueba entra una vez por pasada y cada codigo TOTP sirve una vez.
  workers: 1,
  fullyParallel: false,
  retries: 0,
  timeout: ASISTIDO ? 300_000 : 90_000,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    baseURL: process.env.E2E_URL || 'http://localhost:8081',
    locale: 'es-PE',
    timezoneId: 'America/Lima',
    trace: 'retain-on-failure',
    headless: !ASISTIDO,
    screenshot: 'only-on-failure',
  },
  projects: [
    { name: 'escritorio', use: { ...devices['Desktop Chrome'] } },
    // En modo asistido basta con escritorio: la persona no tiene que marcar la casilla dos veces.
    ...(ASISTIDO ? [] : [{ name: 'movil', use: { ...devices['Pixel 7'] }, testMatch: /publico/ }]),
  ],
});
