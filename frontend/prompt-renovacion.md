# Rediseño UX/UI de PayControl — DP World Logistics

## Contexto
PayControl es nuestra app de gestión de anticipos (solicitud → aprobación → rendición con validación de facturas por IA → Costos → Mesa de partes → Contabilidad). Frontend React + Vite, backend Java, PostgreSQL. La funcionalidad, la arquitectura, el backend y los errores de servidor ya están resueltos y estables. Antes del despliegue (que saldrá temporalmente con el correo de mvilca mientras se aprueba SES) vamos a hacer un **rediseño integral de la capa de presentación**.

Nombre visible de la app: **"PayControl — DP World Logistics"** (header, `<title>`, login, favicon/manifest, PDFs/correos solo si comparten plantilla con el front).

## Restricciones duras (no negociables)
1. **Cero cambios funcionales.** No tocar endpoints, contratos de API, lógica de negocio, validaciones, flujos de aprobación, permisos por rol ni nombres de campos que consuma el backend. Si un cambio visual exige tocar lógica, detente y pregúntame.
2. Todo lo que funciona hoy debe seguir funcionando: mismos roles, mismas rutas, mismos estados (pendiente, observado, vencido, etc.).
3. Accesibilidad **WCAG 2.2 AA**: contraste ≥ 4.5:1 en texto, foco visible en todo elemento interactivo, navegación completa por teclado, `aria-*` correctos, `prefers-reduced-motion` respetado (todas las animaciones se degradan a fade o a nada).
4. Rendimiento: sin regresiones perceptibles. Animar solo `transform` y `opacity`. LCP < 2.5 s en local. No meter librerías pesadas sin justificarlo.
5. Trabajo **incremental y reversible**: una rama `feat/redesign`, commits atómicos por fase, y la app debe compilar y funcionar al cierre de cada fase.

## Fase 0 — Auditoría (entra en plan mode, no edites aún)
- Inventaria el stack real del front: sistema de estilos actual (CSS plano, módulos, Tailwind…), librería de componentes si hay, routing, cómo se gestiona el estado de sesión/rol.
- Lista todas las pantallas por rol (ejecutivo, aprobador, Costos, Mesa de partes, Contabilidad, Administrador) y todos los componentes repetidos.
- Diagnóstico de problemas UX actuales. Ya detecté estos en la vista "Nueva solicitud":
  - Las acciones son **texto subrayado** ("Salir", ítems del menú). Faltan affordance, estados hover/active/focus y jerarquía entre acción primaria y secundaria.
  - El sidebar es una lista plana de texto + descripción, sin estado activo con peso visual ni iconografía consistente.
  - El header es una franja de color sólido sin profundidad. El badge de rol y el email flotan sin estructura.
  - El botón primario deshabilitado ("Nueva solicitud") se lee como roto, no como "pendiente de seleccionar área".
  - El banner de anticipos vencidos es un bloque amarillo genérico. Es la información más crítica de la pantalla y no tiene iconografía, severidad clara ni CTA destacado.
  - El `<select>` es nativo y sin estilo. El card central está perdido en un lienzo vacío.
  - El usuario necesita zoom al 80 % para ver bien: la escala tipográfica y la densidad están mal calibradas.
- Entrégame el plan con: dirección visual propuesta, sistema de tokens, librerías a añadir (con su peso) y orden de fases. **Espera mi aprobación.**

## Dirección visual
**Concepto:** "precisión portuaria serena". Corporativo, confiable y transparente, con calidez y tacto. Moderno sin ser trendy. Inspiración: el orden y la limpieza de Canva, la sobriedad de Linear/Stripe Dashboard y la calidez de Vercel/Geist. Nada estridente, nada "template de admin genérico".

**Relieve y textura (prioridad alta):**
- Sistema de elevación de 4–5 niveles con **sombras en capas** (sombra de contacto corta + sombra ambiental difusa, tintadas con el color de marca, nunca negro puro).
- Superficies con microtextura: ruido/grano SVG muy sutil (opacity 2–4 %) en el fondo de la app y el header. Gradientes suaves (mesh o radial) en zonas hero/header. Bordes de 1 px con highlight interior (`inset 0 1px 0` claro) para dar volumen a cards y botones.
- Profundidad por capas: fondo → superficie → card → popover/modal, cada una distinguible en light y dark.

**Color:**
- Tokens en **OKLCH** como CSS custom properties (`--color-*`), con escala 50–950 por color.
- Base: el azul petróleo actual del header como ancla de marca, refinado. Neutros fríos ligeramente tintados de ese azul (no grises puros). Un acento secundario sutil para estados positivos y destacados.
- Semánticos: success, warning, danger e info, cada uno con variante de fondo suave + borde + texto, válidos en ambos temas.
- **Dark mode y light mode** de primer nivel (no un invert): respeta `prefers-color-scheme`, añade un toggle persistente en el header y una transición suave al cambiar (View Transitions API si está disponible).

**Tipografía:** sutil, amable, de alta legibilidad. Propón 2 opciones (p. ej. Geist, Manrope, Figtree, Plus Jakarta Sans) vía `@fontsource` o self-hosted, sin depender de CDN. Usa variantes tabulares (`font-variant-numeric: tabular-nums`) para montos, fechas y códigos. Escala fluida con `clamp()`, pesos contenidos (400/500/600) e interlineado generoso.

**Espaciado y layout:** grid de 4/8 px, espacios **generosos**, ancho máximo de contenido controlado y uso inteligente del lienzo. Las pantallas no deben quedar con un card huérfano en medio de un vacío.

## Transiciones y movimiento (estilo Canva: continuidad espacial)
Principio: **nada aparece ni desaparece de golpe**. Cada cambio de vista debe mostrar de dónde viene y a dónde va el elemento, para que el usuario nunca pierda el contexto.

- **Shared element / morphing**: una fila o tarjeta de anticipo se expande hasta convertirse en su vista de detalle, y al volver se contrae a su lugar en la lista. Implementa esto con la View Transitions API (`document.startViewTransition` + `view-transition-name` por ID de anticipo). Si la versión de React del proyecto lo soporta, usa el componente `<ViewTransition>`. Como fallback, usa `layoutId` de Motion.
- **Navegación direccional**: avanzar en un flujo (paso 1 → 2 del wizard, lista → detalle) desliza hacia la izquierda y retroceder hacia la derecha. Entre secciones hermanas del sidebar, usa crossfade con un desplazamiento leve (8–12 px).
- **Modales y popovers "zoom from origin"**: se abren escalando desde el botón que los disparó (transform-origin dinámico) y se cierran volviendo a él. El backdrop lleva blur progresivo.
- **Layout animations**: al filtrar, ordenar, aprobar o eliminar, las filas y tarjetas se reacomodan animadas (FLIP) en lugar de saltar. Un anticipo aprobado sale de "Pendientes" con un collapse suave y el contador se actualiza con un count-up.
- **Cambio de tema**: transición circular que se expande desde el toggle (View Transitions + `clip-path`).
- **Scroll-driven**: el header se compacta y gana elevación al hacer scroll, y las secciones del dashboard aparecen al entrar en viewport. Usa CSS `animation-timeline: view()` con fallback a IntersectionObserver.
- **Capa ambiental opcional (`<canvas>`/WebGL)**: solo en login y en el hero del dashboard, un gradiente/mesh animado muy lento o partículas tipo "rutas logísticas" con opacidad baja. Requisitos: pausado con `document.hidden`, desactivado con `prefers-reduced-motion`, sin bloquear el hilo principal (OffscreenCanvas si aplica), presupuesto < 5 % de CPU y fallback estático en SVG/CSS.
- **Coreografía**: en las entradas de vista, primero el contenedor y luego el contenido en stagger (30–50 ms entre elementos, máximo ~8 elementos animados). Para tokens de motion: `--duration-fast: 120ms`, `--duration-base: 200ms`, `--duration-slow: 320ms`, `--ease-out: cubic-bezier(0.2,0,0,1)`, `--ease-emphasized: cubic-bezier(0.3,0,0,1)`. Para morphs y layout, springs de Motion (stiffness ~400, damping ~35).
- **Límites**: ninguna transición puede bloquear la interacción (el usuario puede hacer click durante la animación) y ninguna supera los 400 ms. Con `prefers-reduced-motion`, todo se reduce a crossfade de 120 ms.

## Interacción humano-máquina amigable
La app debe sentirse como un asistente que guía, no como un formulario que exige.

- **Feedback inmediato en cada acción** (< 100 ms): estado de press, loading inline en el botón, toast de resultado con acción contextual ("Ver solicitud") y, cuando el backend lo permita sin cambiar contratos, UI optimista con rollback visual si falla.
- **Deshacer en vez de confirmar** para acciones reversibles (toast con "Deshacer" durante 5–8 s). Los diálogos de confirmación quedan reservados para lo irreversible (rechazar, cerrar rendición) y deben explicar la consecuencia en lenguaje claro.
- **Flujos guiados**: "Nueva solicitud" pasa a ser un wizard con stepper visible (Área → Concepto → Beneficiario → Montos → Revisión), progreso persistente, validación por paso y resumen final antes de enviar. Si el código actual lo permite, guarda borradores localmente.
- **Transparencia del proceso**: cada anticipo muestra un **timeline de aprobación** con quién aprobó, quién falta, cuándo y en qué estado está. La cadena de aprobación debe dejar de ser una caja negra.
- **Subida de facturas**: drag & drop con zona de drop animada, preview en miniatura del PDF, progreso real de subida y un estado de "validando con IA" con skeleton o shimmer. El resultado se muestra comparando lo solicitado contra lo extraído campo por campo, con las discrepancias resaltadas y la acción para corregir al lado.
- **Prevención de errores**: validación inline mientras se escribe (con debounce), formatos guiados (moneda, RUC, BL/Booking con máscara), botones primarios deshabilitados *con tooltip que explica qué falta*, y defaults inteligentes como la última área usada.
- **Mensajes humanos**: microcopy en español peruano neutro y cercano. Los errores dicen qué pasó y qué hacer ("No pudimos subir la factura. Revisa que sea PDF de menos de 10 MB"), nunca códigos crudos. Cada empty state incluye una ilustración, una explicación y un CTA.
- **Eficiencia para usuarios frecuentes**: command palette con `Ctrl/Cmd + K` (buscar anticipo, saltar a sección, crear solicitud), atajos de teclado documentados con `?`, aprobación masiva con selección múltiple y barra de acciones flotante.
- **Orientación constante**: breadcrumbs en vistas profundas, título de página con contexto, badges con conteos en el sidebar (pendientes por rol) y estado del sistema visible (sesión, guardado).
- Toma como checklist las **10 heurísticas de Nielsen**. En la auditoría de la Fase 0, evalúa cada pantalla contra ellas.

## Imágenes e ilustraciones (dirección de arte)
Las imágenes solo entran donde cumplan una función: orientar, dar contexto o humanizar un estado vacío. Nunca son relleno.

- **Estilo único y coherente**: ilustraciones SVG propias de línea fina y formas geométricas suaves, con temática logística/portuaria abstracta (contenedores, grúas, rutas, documentos). Deben usar los tokens de color, de modo que se adapten automáticamente a light/dark mediante `currentColor` y CSS variables. Nada de stock genérico, clip-art ni personas posando.
- **Ubicaciones definidas**:
  - Login: layout dividido, con el formulario a un lado y una composición visual (ilustración o fotografía portuaria tratada con overlay de marca + grano) al otro. En móvil, la imagen pasa a un header compacto.
  - Selección de área: tarjetas con icono o ilustración propia por área.
  - Empty states, errores 404/500 y estados "sin pendientes" (este último con tono de logro).
  - Hero del dashboard: un acento visual sutil, nunca un banner que empuje los KPIs fuera del viewport.
  - Miniaturas reales de facturas/PDF en historial y rendición.
  - Avatares con iniciales y color derivado del nombre cuando no haya foto.
- **Precisión técnica**: aspect ratios fijos (`aspect-ratio`), `object-fit`/`object-position` intencionales, dimensiones explícitas (CLS = 0), AVIF/WebP con `srcset`/`sizes`, `loading="lazy"` y `decoding="async"` fuera del viewport inicial, placeholder blur/LQIP y variantes para dark mode cuando una imagen raster no se adapte.
- **Alineación al grid**: las imágenes respetan el grid de 8 px, el radio de borde de los tokens y la misma elevación que las cards que las contienen.
- **Accesibilidad**: `alt` descriptivo en imágenes informativas y `alt=""` + `aria-hidden` en las decorativas.
- Si falta un asset (por ejemplo, una foto real del puerto), **no lo inventes**: deja un placeholder con la especificación exacta (dimensiones, ratio, tratamiento) en `docs/assets-pendientes.md` para que yo lo provea.

## El "primer impacto"
El **panel general / home** y el **login** deben enamorar en los primeros 3 segundos:
- Header con profundidad (gradiente + grano + elevación), marca "PayControl — DP World Logistics" bien compuesta, avatar/menú de usuario con dropdown (en lugar de "Salir" subrayado), badge de rol refinado y toggle de tema.
- Dashboard tipo bento grid: KPIs de anticipos (pendientes, por rendir, vencidos, montos) con cifras tabulares y animación count-up sutil, accesos rápidos como tarjetas de acción y actividad reciente.
- La alerta de anticipos vencidos debe pasar a ser un componente de severidad claro, con icono, conteo, CTA primario y opción de ver detalle. Debe ser prominente sin ser agresiva.
- El flujo "Seleccione su área" debe sentirse guiado: tarjetas de área seleccionables o combobox con búsqueda, explicación de qué implica cada área y el botón primario habilitándose con una transición visible.

## Responsive
Mobile-first y perfecto en 360, 768, 1024, 1440 y 1920 px. Sidebar → drawer en móvil, tablas → cards o scroll con columnas prioritarias, targets táctiles ≥ 44 px. Nada debe requerir zoom del navegador para verse bien al 100 %.

## Implementación
- Si tienes disponible la skill/plugin `frontend-design` (u otras skills de diseño), cárgalas antes de empezar.
- Construye primero el **design system**: tokens (color, tipografía, espaciado, radios, sombras, motion), theme provider light/dark y componentes base (Button, IconButton, Input, Select/Combobox, Card, Badge, Alert, Table, Modal/Dialog, Toast, Tooltip, Skeleton, EmptyState, Sidebar, Topbar). Después migra pantalla por pantalla.
- Crea una ruta interna `/design-system` (solo para el rol Administrador o solo en dev) que muestre todos los componentes y estados en ambos temas.
- Elimina estilos muertos y valores hardcodeados: todo debe salir de tokens.

## Verificación (obligatoria al cerrar cada fase)
- `build` y lint sin errores. Los tests existentes en verde.
- Con Playwright (o el navegador disponible), captura screenshots de cada pantalla por rol en light/dark × 360/768/1440 px y compáralas con el estado anterior.
- Auditoría con axe/Lighthouse (accesibilidad ≥ 95, sin regresión de performance).
- Recorrido manual de un flujo completo por rol: crear solicitud → aprobar → rendir factura → Costos → Mesa de partes → Contabilidad. Confirma que nada se rompió.
- Al final, entrégame un resumen breve: qué cambió, decisiones de diseño clave, librerías añadidas y cualquier deuda pendiente.
- Graba un GIF/video corto de los flujos clave (lista → detalle, wizard de solicitud, aprobación, cambio de tema) para revisar la continuidad de las transiciones, y prueba con `prefers-reduced-motion` activado y con CPU throttling 4x en DevTools.