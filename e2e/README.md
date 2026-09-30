# Prueba de humo de extremo a extremo

Recorre la aplicación en un navegador de verdad (Playwright) sobre el **bundle de producción**:
el del puerto 8081 en local o el del dominio en la nube. Es **de solo lectura**: no registra
anticipos ni toca SharePoint, así que puede correr contra producción después de cada despliegue.

- `pruebas/publico.spec.ts` — sin sesión: acceso, pedir enlace (respuesta neutra), enlace caducado,
  estado del servidor, la API cerrada sin sesión y las cabeceras de seguridad. En escritorio y móvil.
- `pruebas/autenticado.spec.ts` — con una cuenta de prueba: entra con contraseña y TOTP, abre el
  historial y el formulario, busca en beneficiarios y clientes, y sale.

Los flujos que escriben (registrar, rendir, devolver…) no están aquí: necesitarían una lista de
SharePoint de pruebas, porque la de trabajo dispara la aprobación real. Los cubren las pruebas del
backend (`./mvnw test`) y la prueba manual de cada fase.

## Preparar (una vez)

```powershell
cd e2e
npm install
npx playwright install chromium
```

**Cuenta de prueba** (solo solicitante, sin roles):

1. Administración → Accesos → autoriza `e2e.paycontrol@<un buzón tuyo>` como personal de DP World,
   con la nota «Cuenta de la prueba de extremo a extremo».
2. Abre el enlace, crea la contraseña y, en «Configure su segundo factor», pulsa **«No puedo
   escanear el código»**. Aparece una **clave larga** (32 letras y números, no el código de 6
   dígitos): cópiala para el paso 3 y añádela también a tu aplicación de autenticación. Luego
   escribe el código de 6 dígitos que muestra la aplicación y pulsa **«Activar segundo factor»**.
   Hasta ese botón el factor no existe: si se corre la prueba antes, se queda en esa pantalla.
   Cada vez que se abre esa pantalla se genera una clave nueva: copia la de la misma pantalla en la
   que lo activas.
3. Crea `e2e/.env` (no se versiona):

   ```properties
   E2E_URL=http://localhost:8081
   E2E_EMAIL=e2e.paycontrol@...
   E2E_PASSWORD=...
   E2E_TOTP_SECRET=LA-CLAVE-DEL-PASO-2
   ```

## Correr

```powershell
cd e2e
npm test                                   # contra E2E_URL
$env:E2E_URL="https://app.<dominio>"; npm test   # contra producción
npm run informe                            # informe con capturas de lo que falló
```

Sin la cuenta de prueba, la parte con sesión se salta y avisa. Entre dos pasadas seguidas hay que
dejar pasar 30 s: cada código TOTP sirve una sola vez.
