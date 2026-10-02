# Destinatarios del correo de registro, configurables

Pedido el 02/10/2026. Hasta ahora los destinatarios en copia del correo «Solicitud de anticipo
registrada» estaban fijos en `application.yml` (`paycontrol.correo.casillas`, `defecto`, `paita`):
cambiarlos exigía tocar el servidor.

## Lo que se encontró (02/10/2026)

- **Todas las casillas `dpwl.*` en copia son listas de distribución, no usuarios**: `DPWL Control de
  Costos`, `DPWL Gestion de VB`, `DPWL SLI Analisis`, `DPWL Ops Air`, `DPWL Ops Ocean`,
  `DPWL Costos Paita`. Un buscador solo de usuarios no podría elegirlas.
- `sandro.solorzano@dpworld.com` (Atención al cliente) **ya no existe** en el directorio.
- El directorio tiene **195 251 usuarios** (todo DP World); 914 son de «DP World Logistics». El
  buscador nuevo recorre todo el directorio, así que enseña empresa, departamento y cargo para
  distinguir homónimos.

## Decisiones (02/10/2026)

1. **Qué se elige**: usuarios de todo el directorio (cualquier empresa, cuentas activas) y **listas
   de distribución o grupos con correo**. No se escriben direcciones a mano.
2. **Niveles**:
   - **Área general** (Costos, SLI, FFWW, Atención al cliente, Compras, Transporte): su lista la
     edita el **administrador general**.
   - **Área específica** (Dry, Reefer…): destinatarios **adicionales** que edita su
     **administrador de área** (y el general). Nadie toca lo de otra área.
   - Cada destinatario va en **Para** o en **CC**, y puede limitarse a **una sede**: solo lo recibe
     si el anticipo es de esa sede.
3. **Automáticos fijos**: quien registra, el ejecutivo y la agencia siguen en «Para» siempre.
4. **Paita**: la regla fija pasa a un destinatario de Costos limitado a la sede PAI.
5. **Modo prueba**, como en Avisos: con el modo PRUEBA, cada correo de registro va **solo al buzón
   que envía** (el dueño del token de correo), con una franja que dice a quién le habría llegado
   (Para y CC). Lo cambia el administrador general. Al desplegar arranca en **ACTIVO**, para no
   cambiar lo que pasa hoy. Además hay un botón **«Enviar ejemplo»** por área, que manda un correo
   de muestra a ese buzón con los destinatarios reales que tendría.

## Migración

Se copia lo que había, para que el día del cambio nadie deje de recibir:

| Área general | CC |
|---|---|
| Servicios Logísticos Integrales | DPWL Gestion de VB, DPWL SLI Analisis, Maria Vilca |
| Costos | las tres anteriores + DPWL Control de Costos; DPWL Costos Paita solo en sede PAI |
| FFWW | DPWL Ops Air, DPWL Ops Ocean |
| Atención al cliente | Luis Perez, Eduardo Zapata, sandro.solorzano (marcado «no está en el directorio») |
| Compras, Transporte | lo que antes era «por defecto»: DPWL Gestion de VB, DPWL SLI Analisis, Maria Vilca |

`MAIL_CC_FIJO` (copia fija global por configuración) se mantiene como estaba.

## Dónde se configura

Módulo nuevo **Sistema → Correos de registro**, visible para administradores generales y de área.
El backend vuelve a comprobar quién puede tocar qué; ocultar el botón no es un permiso.

## Aprobación

1. En Correos de registro, Costos muestra lo migrado, y Paita aparece limitado a la sede PAI.
2. Buscar «Gestion de VB» encuentra la lista; buscar un apellido encuentra personas de cualquier
   empresa, con su empresa y cargo.
3. Añadir un destinatario a un área específica como administrador de área funciona; intentar
   tocar otra área, o la lista general, lo rechaza el servidor.
4. «Enviar ejemplo» de Costos con sede PAI llega al buzón de envío con la franja que lista los
   destinatarios reales (incluida DPWL Costos Paita).
5. Con el modo PRUEBA, registrar un anticipo real manda el aviso solo al buzón de envío, con la
   franja. Al volver a ACTIVO, el siguiente llega a los destinatarios reales.
6. «Comprobar en el directorio» marca sandro.solorzano como inexistente.
