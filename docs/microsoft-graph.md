# Microsoft Graph y SharePoint en PayControl

Referencia de las consultas que usa el backend y de cómo entregar las credenciales.

---

## 1. Entregar los refresh tokens

Los tokens **no pasan por el chat ni por ningún archivo temporal**. Van directamente al
`.env`, que está en `.gitignore`.

En Postman, con la colección abierta: **Variables** → columna *Current value* → copia cada
valor. Si aparecen vacías, ejecuta una vez cada petición `prueba_refresh_token*`: el script
de test las rellena.

Pega en `C:\Apps\Paycontrol\.env`:

```
MS_GRAPH_REFRESH_TOKEN=1.AXMAm2z...
MS_SP_REFRESH_TOKEN=1.AXMAm2z...
MS_MAIL_REFRESH_TOKEN=1.AXMAm2z...
```

### Puede que baste con un solo token

En el endpoint v2.0 de Entra, **los refresh tokens no están ligados a un recurso**. El
mismo token se puede canjear por un access token de Graph, de SharePoint o de `Mail.Send`,
siempre que el consentimiento original cubriera esos permisos. Los `client_id` de la
colección (Azure CLI y Office) tienen un consentimiento muy amplio concedido de fábrica,
así que lo más probable es que el mismo valor sirva para las tres variables.

Compruébalo con `GET /api/v1/admin/diagnostico/graph`: informa audiencia por audiencia.

### Caducidad

Los tokens de cliente público caducan a los **90 días de inactividad**, y se invalidan al
cambiar la contraseña o al revocar sesiones. El backend persiste la rotación en la tabla
`ms_credential`: cada canje devuelve un token nuevo que sustituye al anterior, de modo que
mientras el servicio funcione la cadena se mantiene viva sola.

Si se rompe, `ms_credential.ultimo_error` dice por qué.

---

## 2. Las dos listas tienen forma distinta

Esto condiciona cómo se consulta cada una.

### ANTICIPOS: base de datos por filas

Cada fila es un registro completo y coherente.

```http
# Página de elementos con todos sus campos
GET /sites/{siteId}/lists/{listId}/items?$expand=fields&$top=999

# Un elemento concreto
GET /sites/{siteId}/lists/{listId}/items/{id}?$expand=fields

# Filtrado por campo
GET /sites/{siteId}/lists/{listId}/items?$expand=fields&$filter=fields/Email_usuario eq 'x@pe.dpworld.com'
Prefer: HonorNonIndexedQueriesWarningMayFailRandomly

# Solo lo que cambió desde la última consulta
GET /sites/{siteId}/lists/{listId}/items/delta

# Alta
POST /sites/{siteId}/lists/{listId}/items
{ "fields": { "Title": "...", "Importe": 100 } }

# Edición
PATCH /sites/{siteId}/lists/{listId}/items/{id}/fields
{ "Estado": "Enviado a costos" }
```

Sobre el filtrado: SharePoint solo admite `$filter` sobre columnas **indexadas**. Sin
índice hace falta la cabecera `Prefer` de arriba y, como su nombre advierte, la consulta
puede fallar de forma intermitente en listas grandes. Por eso el historial de la
aplicación se resuelve contra el espejo en Postgres y no contra Graph.

La paginación se sigue con `@odata.nextLink`, tal cual viene. Reconstruir el `$skiptoken` a
mano es innecesario y frágil.

### LISTA DE CUENTAS BANCARIAS: catálogos por columnas

No es una tabla: cada columna es un catálogo independiente y las filas no guardan relación
entre sí. Traer todos los campos para leer una columna desperdicia la mayor parte de la
respuesta.

```http
# Solo la columna que interesa
GET /sites/{siteId}/lists/{listId}/items?$expand=fields($select=Cliente_4)&$top=999
```

Implementado en `SharePointListClient.valoresDeColumna(...)`.

Bloques que **sí** son coherentes por fila, y por eso se leen juntos:

| Bloque | Columnas |
|---|---|
| Beneficiario | `titulo`, `Ruc_Beneficiario`, `Cuenta_Bancaria_Registrada`, `moneda` |
| Ejecutivo | `Ejecutivos`, `Aprobador_claims`, `dry_x002d_reefer` |
| Correlativo FFWW | fila con `id` = 1, columna `Ruc_cliente` |

---

## 3. Resolver identificadores

### Site id a partir de la URL

Graph exige el identificador compuesto `host,siteCollectionId,siteId`. Se obtiene de la
ruta legible:

```http
GET /sites/dpworld.sharepoint.com:/sites/DPWPE-vistosbuenos
```

La respuesta trae `id` en el formato compuesto. `SharePointListClient.resolverSiteId(...)`
lo hace y lo cachea, así que basta configurar `SP_CUENTAS_WEB_URL` y dejar
`SP_CUENTAS_SITE_ID` vacío.

Para buscar un sitio sin conocer su ruta: `GET /sites?search=vistosbuenos`.

### Lista por nombre

```http
GET /sites/{siteId}/lists?$select=id,name,displayName,webUrl
```

`SharePointListClient.buscarListaPorNombre(...)` filtra por `displayName`.

### Nombres internos de columna

El punto que más problemas da: el CSV muestra etiquetas traducidas y la API exige nombres
internos, algunos codificados.

```http
GET /sites/{siteId}/lists/{listId}/columns
```

| Nombre visible | Nombre interno |
|---|---|
| BL | `Referencia` |
| BK | `REFERENCIA_BK` |
| Razón Social Beneficiario | `RazonSocial` |
| Tipo de operación | `Tipodeoperaci_x00f3_n` |
| Código Anticipo | `C_x00f3_digoAnticipo` |
| dry-reefer | `dry_x002d_reefer` |

El patrón `_x00f3_` es el código del carácter en hexadecimal: `ó` = U+00F3, `-` = U+002D.

### Columnas de tipo persona

Al leer, Graph devuelve `<Nombre>LookupId`, un entero sin más contexto. El correo se
obtiene cruzándolo con los usuarios del sitio:

```http
GET {webUrl}/_api/web/siteusers?$select=Id,Title,Email
```

Es el mecanismo que permite completar `ejecutivo.email` desde `Aprobador_claims`, dato que
el export a CSV pierde porque lo convierte en nombre para mostrar.

Al escribir hay que enviar el identificador, y en las columnas de varios valores declarar
además el tipo:

```json
{
  "AprobadoresLookupId@odata.type": "Collection(Edm.Int32)",
  "AprobadoresLookupId": [1256, 473, 586],
  "Asignado_aLookupId": 1256
}
```

Para dar de alta a alguien que aún no existe en el sitio:
`POST {webUrl}/_api/web/ensureuser` con `{"logonName": "i:0#.f|membership|correo@dominio"}`.

---

## 4. Comprobar que todo funciona

Tres endpoints, todos con rol ADMIN:

```http
GET /api/v1/admin/diagnostico/graph      # audiencias y resolución de sitios
GET /api/v1/admin/diagnostico/columnas   # esquema real de ambas listas
GET /api/v1/admin/diagnostico/usuarios   # usuarios con su LookupId y correo
```

Ninguno devuelve tokens ni fragmentos de token: solo si la audiencia responde.

Después, la carga inicial:

```http
POST /api/v1/admin/sincronizacion/usuarios     # LookupId ↔ correo
POST /api/v1/admin/sincronizacion/ejecutivos   # rellena ejecutivo.email
POST /api/v1/admin/sincronizacion/backfill     # histórico fiel
```

---

## 5. Lo que no se hace, y por qué

**No se escribe a la vez en SharePoint y en Postgres.** Si una de las dos escrituras falla
los sistemas divergen en silencio y no hay forma de saber cuál tiene razón. El orden es
siempre SharePoint primero, espejo después; los cambios ajenos (los que hace la Power App
de aprobación) entran por consulta incremental.

**No se pagina releyendo la lista entera.** `delta` devuelve solo lo modificado, lo que
evita recorrer 3 767 elementos cada cinco minutos para detectar dos aprobaciones.
