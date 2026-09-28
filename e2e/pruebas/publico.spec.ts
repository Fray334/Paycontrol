import { expect, test } from '@playwright/test';

/**
 * Lo que se ve sin sesion. No escribe nada salvo un intento no autorizado con un correo
 * inexistente (.invalid), que queda en la auditoria como cualquier otro.
 */

test('la pantalla de acceso carga sin errores', async ({ page }) => {
  const errores: string[] = [];
  page.on('pageerror', (e) => errores.push(e.message));
  await page.goto('/');
  await expect(page.getByRole('button', { name: 'Ingresar' })).toBeVisible();
  await expect(page.getByLabel('Correo')).toBeVisible();
  expect(errores).toEqual([]);
  // La pagina no se desborda a lo ancho (en movil sobre todo).
  const ancho = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(ancho).toBeLessThanOrEqual(0);
});

test('pedir el enlace responde lo mismo sin revelar si el correo existe', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('button', { name: '¿Primera vez u olvidó su contraseña?' }).click();
  await page.getByLabel('Correo').fill('e2e-no-autorizado@paycontrol.invalid');
  await page.getByRole('button', { name: 'Enviarme el enlace' }).click();
  await expect(page.getByRole('status')).toContainText('Si su correo está autorizado');
});

test('un enlace de contraseña falso o caducado se rechaza', async ({ page }) => {
  await page.goto('/definir-contrasena?oobCode=E2E-CODIGO-FALSO');
  await expect(page.getByRole('alert')).toContainText('ya se usó o caducó');
  await page.getByRole('button', { name: 'Ir a la pantalla de acceso' }).click();
  await expect(page.getByRole('button', { name: 'Ingresar' })).toBeVisible();
});

test('el servidor funciona y la autenticacion esta operativa', async ({ request }) => {
  const r = await request.get('/api/v1/publico/estado');
  expect(r.ok()).toBeTruthy();
  const estado = await r.json();
  expect(estado.autenticacionOperativa).toBe(true);
  // El reloj del servidor esta en hora (el contador del codigo depende de el).
  expect(Math.abs(estado.ahora - Date.now())).toBeLessThan(60_000);
});

test('sin sesion, la API no entrega datos', async ({ request }) => {
  for (const ruta of ['/api/v1/admin/accesos', '/api/v1/avisos/mios', '/api/v1/catalogos/beneficiarios?q=sa']) {
    const r = await request.get(ruta);
    expect(r.status(), ruta).toBe(401);
  }
});

test('la pagina lleva las cabeceras de seguridad', async ({ request }) => {
  const r = await request.get('/');
  const h = r.headers();
  expect(h['content-security-policy']).toContain("frame-ancestors 'none'");
  expect(h['x-frame-options']).toBe('DENY');
  expect(h['x-content-type-options']).toBe('nosniff');
});
