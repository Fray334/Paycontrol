# F6 · Autorregistro con lista blanca

Pedido el 28/09/2026. Sustituye el filtro por dominio (`AUTH_ALLOWED_DOMAINS`) por una lista de
correos autorizados, y deja que cada persona autorizada cree su propia cuenta.

## Por qué cambia

Las **agencias de aduana** también registran solicitudes, con correos de cualquier proveedor
(Gmail, Hotmail, Outlook, dominio propio, 365…). Con el filtro por dominio solo entraban
`pe.dpworld.com` y `dpworld.com`. Hasta hoy ninguna agencia registró directamente: los 4 669
anticipos tienen `Email_usuario` de `pe.dpworld.com`, y las agencias solo aparecen en
`Email_agencia`, en copia del correo. Que registren ellas mismas es nuevo.

## Decisiones (28/09/2026)

1. **Lista blanca por correo**, no por dominio. Nadie entra si su correo no está en la lista y
   activo, salvo el administrador de arranque (`ADMIN_EMAILS`), que no se puede quedar fuera.
   Se comprueba **en cada petición**, no solo al registrarse: desactivar un correo corta el acceso
   al instante y cierra sus sesiones.
2. **Dos fuentes**:
   - **automática**, para el personal de DP World: los correos con los que ya se registraron
     anticipos (`Email_usuario`), los ejecutivos activos traducidos a su correo de acceso
     (`persona_alias`) y quien tenga un rol o sea administrador. El 28/09 son **60 correos**
     (51 que registraron y 36 ejecutivos, que en su mayoría coinciden). Se actualiza en cada
     sincronización. Un @dpworld.com cualquiera no puede registrarse.
   - **manual**, desde **Administración → Accesos**: las agencias y cualquier persona interna que
     aún no aparece. Una agencia se anota con el nombre de la agencia.
   Un correo automático que el administrador desactiva **no vuelve** en la sincronización.
3. **Agencia = solicitante**: registra a nombre de un ejecutivo de DP World, ve lo que registró y
   rinde sus facturas. Su deuda cuenta para ella y para el ejecutivo, como la de cualquiera. **Nunca
   recibe roles** de bandeja, tablero ni administración: el servidor lo rechaza al asignarlos y
   los ignora al entrar.
4. **Autorregistro**: en la pantalla de acceso, «¿Primera vez o olvidó su contraseña?» pide el
   correo. Si está autorizado, el servidor crea la cuenta (si no existe) y envía desde el buzón
   corporativo un enlace para **definir la contraseña**. Después, el segundo factor TOTP como
   hasta ahora. El mismo camino sirve para recuperar la contraseña.
5. **Respuesta neutra**: esté o no autorizado, la pantalla dice lo mismo («si su correo está
   autorizado, recibirá un enlace en unos minutos»), para no revelar qué correos tienen acceso. El
   intento no autorizado queda en la auditoría y el administrador lo ve en el panel, con un botón
   para autorizarlo.
6. **La cuenta la crea el servidor** con el SDK Admin de Firebase, sin contraseña y con el correo
   marcado como verificado. Es seguro porque la única forma de ponerle contraseña es el enlace
   enviado a ese buzón. Hace falta porque Firebase exige correo verificado para inscribir el TOTP.
   Si ya existía una cuenta **sin verificar y sin segundo factor** (creada por fuera), se le
   invalida la contraseña y se cierran sus sesiones antes de enviar el enlace: nadie puede
   adelantarse al dueño del correo.
7. **En Firebase se desactiva el registro libre** (Authentication → Settings → User actions →
   quitar «Enable create (sign-up)»). No es la barrera (lo es la lista, en cada petición), pero
   evita cuentas huérfanas.
8. **Límites**: un enlace por correo por minuto y cinco al día; el límite por IP que ya existe y
   Turnstile cuando esté activo. El trabajo se hace después de responder, para que el tiempo de
   respuesta tampoco revele nada.
9. **Segundo factor perdido** (teléfono cambiado): el administrador lo restablece desde el panel;
   al volver a entrar se le pide inscribirlo de nuevo.

## Administración → Accesos

- Lista con filtros (internos, agencias, desactivados, sin cuenta) y buscador. Por fila: correo,
  tipo, agencia, origen (automático/manual), estado de la cuenta (sin cuenta, sin contraseña, sin
  segundo factor, activa y último acceso).
- Autorizar un correo: tipo (interno o agencia), nombre de la agencia (obligatorio si es agencia),
  nota, y «enviar el enlace ahora».
- Acciones: enviar enlace, desactivar (con motivo), reactivar, restablecer segundo factor.
- **Intentos no autorizados** de los últimos 30 días, con «Autorizar».
- **Cuentas sin autorización**: cuentas de Firebase cuyo correo no está en la lista (hoy no
  podrían entrar).

## Aprobación

1. Un correo de agencia autorizado a mano (por ejemplo, un Gmail tuyo) completa el ciclo solo:
   pide el enlace, lo recibe desde el buzón corporativo, define su contraseña, inscribe su TOTP y
   entra. Registra un anticipo a nombre de un ejecutivo y lo ve en su historial.
2. Un correo no autorizado ve el mismo mensaje, no recibe nada y aparece en «Intentos no
   autorizados».
3. Desactivar el correo de la agencia la saca en la siguiente petición; reactivarlo le devuelve el
   acceso.
4. Asignar un rol de bandeja a la agencia lo rechaza el servidor.
5. «¿Olvidó su contraseña?» con una cuenta existente cambia la contraseña y conserva el TOTP.
6. El personal de DP World que ya entraba sigue entrando sin hacer nada.
