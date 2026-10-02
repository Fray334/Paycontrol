# Rediseño UX/UI de PayControl — Fase 0: auditoría y plan

Pedido el 03/10/2026 (`frontend/prompt-renovacion.md`). Este documento es la Fase 0: auditoría y
plan, sin tocar código. Lámina visual de la dirección propuesta:
<https://claude.ai/artifact/25imVq4Qp9rNs9JuokaCht> (panel de inicio, componentes, color, relieve y
tipografía; con opciones A/B y claro/oscuro).

## 1. Inventario del frontend

| Aspecto | Hoy |
|---|---|
| Stack | React 19 + Vite 7 + TypeScript. Sin librería de componentes |
| Estilos | Un solo `estilos.css` de **1 687 líneas**, CSS plano global, ~215 clases |
| Tokens | 15 variables CSS; **104 colores escritos a mano**; 13 tamaños de letra en px; 5 radios |
| Temas | Solo claro. Ni `prefers-color-scheme` ni `prefers-reduced-motion` |
| Iconos | Caracteres Unicode (`＋ ☰ ⊕ ◧ ◨ ◩ ▤ ✉ ⚙`) en el menú |
| Acciones | **57 botones `boton-texto`** (texto subrayado): Salir, Volver, Quitar, Añadir… |
| Enrutado | Por estado (`App.tsx` → `Principal.tsx` con `modulo`). `react-router-dom` instalado pero sin uso |
| Sesión y rol | `SesionContexto` (perfil del backend: `esAdmin`, `roles`, `areasAdministradas`) |
| Pruebas | Vitest (6) y Playwright e2e (15), que se apoyan en etiquetas y roles accesibles |

### Pantallas por rol

| Rol | Pantallas |
|---|---|
| Todos (solicitante, agencia) | Acceso, código TOTP, inscripción 2FA, definir contraseña · Nueva solicitud (selección de área → formulario → confirmación) · Historial y rendición (filtros, tabla, detalle con documentos, expediente, rendición, confirmar pago) · Beneficiarios y clientes |
| Costos / Mesa de partes / Contabilidad | Bandeja de su área (filtros, expediente, observar/devolver/aprobar, deshacer 5 min); Costos además saldos abiertos y facturas de directos |
| Tablero (y admins) | Pendientes por rendir |
| Admin de área | Tablero de su área · Correos de registro (sus áreas) · gestión de anticipos de su área |
| Admin general | Administración (aprobadores, accesos, identidad, sincronización, histórico, avisos, particiones) · Correos de registro |

**Aprobar no ocurre en PayControl**: los aprobadores siguen en Power Automate. PayControl muestra el
estado de aprobación, no lo cambia.

### Componentes repetidos (candidatos a componente base)

Botón (5 variantes ad hoc), campo, select nativo, buscador con lista (`BuscadorCatalogo`,
`BuscadorPersona`, buscador del directorio), tarjeta, chip de estado, aviso (error/ok/info/bloqueo),
tabla (9 tablas), diálogo (`DialogoConfirmacion`), zona de archivos, segmentado, pestañas, contador.

## 2. Diagnóstico

Capturas del estado actual (rol solicitante, 1440 y 390 px) tomadas el 03/10.

**Lo que confirma el prompt:**
- Las acciones son texto subrayado («Salir», «Volver», «¿No está en la lista? Registrarlo», «+ Añadir otro BL»). No tienen forma, ni estados de hover, pulsado y foco, ni jerarquía entre primaria y secundaria.
- La cabecera es una franja azul plana. El correo flota a la derecha y «Salir» está subrayado.
- El menú lateral es una lista con iconos Unicode desiguales. El activo solo se distingue por un fondo celeste muy suave.
- «Nueva solicitud» deshabilitado parece roto: no dice que falta elegir el área.
- El aviso de vencidos es un bloque amarillo genérico, sin icono, severidad ni acción principal.
- Hay `<select>` nativos sin estilo, y la tarjeta central queda perdida en un lienzo vacío (inicio e historial vacío).
- Escala tipográfica pequeña (13–15 px) y densidad irregular: de ahí el zoom al 80 %.

**Más hallazgos:**
- **No hay panel de inicio.** Se entra directo a «Seleccione su área»: la primera impresión es un formulario de un campo.
- **El formulario es una sola columna de 13 campos numerados**, sin agrupar, y los numerales («1. Sede») suplen la falta de pasos.
- **Historial vacío:** «Todavía no hay anticipos registrados», sin explicación ni acción.
- **Siete filtros siempre abiertos** ocupan media pantalla antes de la tabla.
- **Móvil:** la cabecera ocupa ~120 px con el correo y «Salir» en otra línea, y las tablas no tienen versión en tarjetas.
- **Accesibilidad:** el foco depende del navegador, los iconos no tienen nombre accesible y no hay `prefers-reduced-motion`. El contraste es en general correcto.

### Heurísticas de Nielsen (resumen por pantalla)

| Pantalla | Falla principal | Heurística |
|---|---|---|
| Acceso | Ya está bien guiado (enlace, captcha invisible, mensajes) | — |
| Selección de área | Botón deshabilitado sin motivo; un único campo sin contexto | 1 Visibilidad del estado · 10 Ayuda |
| Formulario | 13 campos sin agrupar; «Registrarlo» saca del formulario; errores solo al enviar | 6 Reconocer antes que recordar · 5 Prevención de errores · 8 Diseño minimalista |
| Historial | Filtros siempre abiertos; vacío sin acción; detalle sin línea de tiempo visual | 8 Minimalista · 1 Visibilidad · 10 Ayuda |
| Rendición | La lectura con IA no muestra progreso; diferencias en tabla densa | 1 Visibilidad · 9 Reconocer y recuperarse de errores |
| Bandejas | Acciones como texto; sin conteos en el menú; deshacer poco visible | 4 Consistencia · 3 Control y libertad · 7 Eficiencia |
| Administración | 7 pestañas de densidad desigual; tablas sin vista móvil | 4 Consistencia · 8 Minimalista |
| General | Sin búsqueda global ni atajos; sin tema oscuro | 7 Flexibilidad y eficiencia |

## 3. Lo que el prompt pide y choca con «cero cambios funcionales»

Ninguno de estos puntos se hace sin tu decisión:

| Pedido | Problema | Propuesta |
|---|---|---|
| Línea de tiempo de aprobación «quién aprobó y quién falta» | La aprobación ocurre en Power Automate; PayControl solo conoce `Status_aprob`. La cadena de aprobadores no llega al frontend | Mostrar la línea de tiempo **del expediente** (eventos que ya existen) más el estado de aprobación. La cadena completa necesitaría exponer un dato nuevo en la API: decisión tuya |
| Aprobación masiva con selección múltiple | En PayControl no se aprueba. En las bandejas, actuar sobre varios expedientes cambia el comportamiento | Fuera del rediseño; propuesta aparte si interesa |
| UI optimista con rollback | SharePoint es la fuente de verdad y una escritura puede fallar después | No. Respuesta inmediata con estado de carga en el botón |
| Miniaturas reales de facturas PDF | Requiere pdf.js (~300 KB) | Icono de tipo + vista previa al pulsar, con pdf.js cargado solo entonces. Decisión tuya |
| Panel de inicio nuevo | Es una pantalla nueva, aunque solo use datos que ya existen (`/avisos/mios`, historial, conteos de bandeja) | Lo recomiendo: es «el primer impacto» que pides |
| Wizard de nueva solicitud | Cambia la presentación, no los datos ni las validaciones del servidor | Sí: mismos campos y mismo envío, en 5 pasos |
| Borradores locales | Solo en el navegador | Sí, en `sessionStorage` (sin datos sensibles en disco) |

## 4. Dirección visual

**Concepto:** «precisión portuaria serena». Ordenado como Canva, sobrio como Linear y Stripe, con el
relieve y el grano del prompt y los colores de la marca DP World.

### Color — decisión tuya (comparables en la lámina)

- **A · Índigo DP World (recomendada).** El índigo del logo y de la web es el ancla (`#2f2b8f`). El esmeralda de la ola marca lo logrado y lo cerrado, y el coral queda para detalles de marca. Los neutros llevan un tinte índigo. Es la marca que enseñaste, y en la presentación a DP World se leerá como suya.
- **B · Petróleo refinado.** Es el azul actual (`#17607f`), afinado. Supone menos cambio para quien ya usa la aplicación, pero no es un color de DP World: viene de la Power App antigua.

Los tokens se definen en OKLCH (escala 50–950 por color), con claro y oscuro diseñados por separado, sin invertir uno en otro. Los semánticos (éxito, aviso, peligro, info) tienen fondo suave, borde y texto en ambos temas, con contraste AA.

### Tipografía — decisión tuya

- **Manrope (recomendada):** cálida y técnica a la vez, con cifras tabulares nativas para montos y códigos.
- **Figtree:** más «ingenua» y redondeada, más amable, pero algo menos precisa en tablas.
- **Archivo ancha**, solo para el nombre «PayControl» y el acceso, como los titulares de DP World.

Las tres se alojan en el propio servidor con `@fontsource`, sin CDN. La escala es fluida con `clamp()`, el texto base pasa de 15 a **16 px** y los pesos son 400, 500 y 600.

### Relieve, espacio y movimiento

- **Elevación:** 5 niveles, cada uno con una sombra de contacto y otra ambiental, teñidas de la marca. Brillo interior de 1 px en tarjetas y botones, y grano SVG al 3–5 % en el lienzo y la cabecera.
- **Espaciado y radios:** cuadrícula de 4/8 px; radios de 6, 10, 14 y 20.
- **Movimiento:** los tokens del prompt (120/200/320 ms, curvas de salida). Se anima solo `transform` y `opacity`. Con `prefers-reduced-motion`, un fundido de 120 ms.

## 5. Arquitectura de estilos

Se mantiene CSS sin framework. Pasar a Tailwind obligaría a reescribir las 215 clases de todos los
componentes a la vez, sin ganar nada visible. En su lugar:

- `estilos/tokens.css` (color, tipografía, espacio, radios, sombras, movimiento, claro/oscuro), `estilos/base.css` y un `.css` por componente base.
- Capas `@layer tokens, base, componentes, pantallas, legado`: el CSS antiguo convive en `legado` mientras se migra pantalla a pantalla y se borra al final.

## 6. Librerías propuestas (peso aproximado, gzip)

| Librería | Para qué | Peso |
|---|---|---|
| `@fontsource-variable/manrope` + `archivo` (subconjunto latino) | Tipografía alojada | ~45 KB de fuentes (no JS) |
| `lucide-react` | Iconos consistentes; solo se empaquetan los usados | ~1 KB por icono (~30 KB) |
| `@radix-ui/react-*` (dialog, dropdown-menu, popover, tooltip, tabs) | Accesibilidad: foco, teclado, ARIA | ~35–45 KB |
| `motion` con `LazyMotion` | Reordenar listas (FLIP), elemento compartido, resortes | ~18 KB iniciales + ~15 KB al usar layout |
| `cmdk` | Paleta de comandos `Ctrl+K` | ~10 KB |
| `sonner` | Avisos con «Deshacer» | ~10 KB |
| **No:** Tailwind, MUI, Chakra, librerías de gráficos, WebGL | — | — |

En total, unos 120–150 KB de JS. La mayoría se puede cargar después del acceso, cuando ya se hayan
pintado las pantallas. Las transiciones entre vistas y el cambio de tema usan la **View Transitions
API** nativa (0 KB), soportada en Edge y Chrome, que son los navegadores de DP World. En los demás
hay fundido.

## 7. Fases (rama `feat/redesign`, un commit por paso, la app funciona al cerrar cada fase)

| Fase | Contenido | Se aprueba con |
|---|---|---|
| **1 · Sistema de diseño** | Tokens, tema claro/oscuro con interruptor y transición circular, fuentes, componentes base (Button, IconButton, Input, Select/Combobox, Card, Badge/Chip, Alert, Table, Dialog, Toast, Tooltip, Skeleton, EmptyState) y ruta `/diseno` (solo administradores y desarrollo) | La ruta `/diseno` en ambos temas |
| **2 · Estructura** | Cabecera (degradado, grano, marca, menú de usuario, rol, tema, se compacta al desplazar), menú lateral (iconos, activo, conteos, cajón en móvil), transiciones entre módulos, `Ctrl+K` y atajos con `?` | Navegar todos los módulos de tu rol |
| **3 · Acceso** | Acceso dividido con composición portuaria, código TOTP, inscripción 2FA y definir contraseña | Entrar, en claro y oscuro, en escritorio y móvil |
| **4 · Panel de inicio** | Bento de cifras, alerta de vencidos con severidad, accesos rápidos, actividad reciente y selección de área en tarjetas | Los «3 segundos» |
| **5 · Nueva solicitud** | Wizard de 5 pasos, borrador en la sesión, validación por paso y resumen | Registrar un anticipo real de prueba |
| **6 · Historial y rendición** | Filtros plegables, tabla que pasa a tarjetas en móvil, fila que se expande en detalle, línea de tiempo del expediente, rendición con arrastrar y lectura con IA animada | Rendir una factura |
| **7 · Bandejas, tablero y catálogos** | Costos, Mesa de partes, Contabilidad, saldos, tablero, beneficiarios y clientes | Mover un expediente y deshacer |
| **8 · Administración** | Las 7 pestañas, Correos de registro y Accesos | Recorrido de administrador |
| **9 · Pulido** | Estados vacíos e ilustraciones, 404/errores, textos, axe ≥ 95, Lighthouse, capturas claro/oscuro × 360/768/1440, movimiento reducido, CPU ×4 y vídeo de los flujos | Recorrido completo por rol |

**Verificación de cada fase:**
- `npm run build`, las 6 pruebas de Vitest y las 15 de extremo a extremo en verde (los selectores son por rol y etiqueta, así que deben sobrevivir).
- Capturas antes y después.
- Tu aprobación antes de pasar a la siguiente fase.

## 8. Recursos que no se inventan (`docs/assets-pendientes.md`)

- **Logo oficial de DP World** en SVG (versión horizontal y símbolo, para fondo claro y oscuro), con permiso de uso de marketing.
- **Fotografía portuaria** para el acceso: Callao o Paita, al menos 2400×1600, en horizontal, con permiso de uso. Mientras no llegue, el acceso lleva una composición de líneas y degradado.

## 9. Decisiones que necesito

1. Color: **A · Índigo DP World** o B · Petróleo.
2. Tipografía: **Manrope** o Figtree.
3. ¿Panel de inicio nuevo como primera pantalla? (recomendado)
4. ¿Línea de tiempo con la cadena de aprobadores? Necesitaría exponer un dato nuevo en la API.
5. ¿Vista previa de PDF cargando pdf.js bajo demanda?
6. ¿Apruebas las librerías del punto 6?
