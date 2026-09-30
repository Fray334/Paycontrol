import { expect, test, type Page } from '@playwright/test';
import { TOTP } from 'otpauth';

/**
 * Recorrido con sesion de una cuenta de prueba SOLICITANTE, de solo lectura: entra con contrasena y
 * TOTP, abre el historial, abre el formulario y busca en los catalogos (lo que se rompio en el
 * bundle ofuscado con el campo Cliente), y sale. No registra nada: SharePoint no se toca.
 */

const EMAIL = process.env.E2E_EMAIL;
const CONTRASENA = process.env.E2E_PASSWORD;
const SECRETO = process.env.E2E_TOTP_SECRET;

test.skip(!EMAIL || !CONTRASENA || !SECRETO, 'Falta la cuenta de prueba en e2e/.env (ver e2e/README.md)');

let ultimoPeriodo = -1;

/**
 * Codigo TOTP con margen: si al actual le quedan menos de 5 s, o ya se uso en esta pasada (cada
 * codigo sirve una vez), se espera al siguiente.
 */
async function codigoFresco(): Promise<string> {
  const totp = new TOTP({ secret: SECRETO!, digits: 6, period: 30 });
  const ahora = () => Math.floor(Date.now() / 1000);
  while (30 - (ahora() % 30) < 5 || Math.floor(ahora() / 30) === ultimoPeriodo) {
    await new Promise((r) => setTimeout(r, 1000));
  }
  ultimoPeriodo = Math.floor(ahora() / 30);
  return totp.generate();
}

async function entrar(page: Page) {
  await page.goto('/');
  await page.getByLabel('Correo').fill(EMAIL!);
  await page.getByLabel('Contraseña').fill(CONTRASENA!);
  await page.getByRole('button', { name: 'Ingresar' }).click();
  // Sin segundo factor inscrito, Firebase deja pasar y la app pide inscribirlo: la prueba no puede
  // hacerlo por la cuenta (el secreto nuevo solo lo ve quien esta delante). Se dice claro y no se
  // espera a que venza el tiempo (30/09/2026: la cuenta se probo antes de activar el factor).
  const pantalla = await Promise.race([
    page.getByRole('button', { name: 'Confirmar' }).waitFor().then(() => 'codigo' as const),
    page.getByRole('button', { name: 'Activar segundo factor' }).waitFor().then(() => 'inscripcion' as const),
  ]);
  if (pantalla === 'inscripcion') {
    throw new Error(
      'La cuenta de prueba no tiene segundo factor. Entra con ella en el navegador, pulsa «No puedo escanear el ' +
        'código», copia la clave a E2E_TOTP_SECRET y a tu aplicación, escribe el código de 6 dígitos y pulsa ' +
        '«Activar segundo factor». Después, vuelve a correr la prueba.',
    );
  }
  await page.getByLabel('Código de verificación').fill(await codigoFresco());
  await page.getByRole('button', { name: 'Confirmar' }).click();
  await expect(page.getByRole('button', { name: 'Salir' })).toBeVisible({ timeout: 30_000 });
}

test('recorrido de solo lectura con la cuenta de prueba', async ({ page }) => {
  const errores: string[] = [];
  page.on('pageerror', (e) => errores.push(e.message));

  await test.step('entra con contraseña y segundo factor', async () => {
    await entrar(page);
  });

  await test.step('el historial carga', async () => {
    await page.getByRole('button', { name: /Historial y rendición/ }).first().click();
    await expect(page.getByRole('heading', { name: 'Historial de anticipos' })).toBeVisible();
    await expect(page.locator('.aviso-error')).toHaveCount(0);
  });

  await test.step('el formulario abre y los catálogos responden', async () => {
    await page.getByRole('button', { name: /Nueva solicitud/ }).first().click();
    const area = page.locator('#area-general');
    await expect(area).toBeVisible();
    // Un area que no sea FFWD: FFWD no tiene el campo Cliente.
    const valor = await area.locator('option').evaluateAll((os) =>
      (os as HTMLOptionElement[]).map((o) => o.value).find((v) => v && v !== 'FFWW'),
    );
    await area.selectOption(valor!);
    const subarea = page.locator('#subarea');
    if (await subarea.isVisible()) {
      await subarea.selectOption({ index: 1 });
    }
    await page.getByRole('button', { name: 'Nueva solicitud', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Solicitud de anticipo' })).toBeVisible();

    await page.getByPlaceholder('Escriba el nombre o el RUC…').fill('SAC');
    await expect(page.getByRole('listbox').getByRole('option').first()).toBeVisible({ timeout: 15_000 });
    await page.keyboard.press('Escape');

    await page.getByPlaceholder('Escriba para buscar entre los clientes…').fill('SA');
    await expect(page.getByRole('listbox').getByRole('option').first()).toBeVisible({ timeout: 15_000 });
    await page.keyboard.press('Escape');
  });

  await test.step('sale', async () => {
    await page.getByRole('button', { name: 'Salir' }).click();
    await expect(page.getByRole('button', { name: 'Ingresar' })).toBeVisible();
  });

  expect(errores).toEqual([]);
});

test('una sesión que no pasó el captcha no recibe datos', async ({ page, request }) => {
  // Se impide que la aplicacion verifique la sesion, como le pasaria a quien entra a Firebase por
  // fuera de la pantalla, y se usa su token de Firebase directamente contra la API.
  await page.route('**/api/v1/sesion/verificar', (r) => r.abort());
  let autorizacion: string | undefined;
  page.on('request', (r) => {
    const h = r.headers()['authorization'];
    if (h && r.url().includes('/api/')) autorizacion = h;
  });
  await page.goto('/');
  await page.getByLabel('Correo').fill(EMAIL!);
  await page.getByLabel('Contraseña').fill(CONTRASENA!);
  await page.getByRole('button', { name: 'Ingresar' }).click();
  await page.getByLabel('Código de verificación').fill(await codigoFresco());
  await page.getByRole('button', { name: 'Confirmar' }).click();
  await expect.poll(() => autorizacion, { timeout: 30_000 }).toBeTruthy();

  const r = await request.get('/api/v1/historial/perfil', { headers: { Authorization: autorizacion! } });
  expect(r.status()).toBe(401);
  expect((await r.json()).motivo).toBe('humano_no_verificado');
  // Y la aplicacion no deja pasar: no llega al menu.
  await expect(page.getByRole('button', { name: 'Salir' })).toHaveCount(0);
});

test('una cuenta sin rol de administrador no entra a la administración', async ({ request }) => {
  // Sin token la API responde 401; con el de la cuenta de prueba, 403. Lo segundo lo cubre la
  // matriz de roles en el backend; aqui basta con que la ruta no quede abierta.
  const r = await request.get('/api/v1/admin/accesos');
  expect([401, 403]).toContain(r.status());
});
