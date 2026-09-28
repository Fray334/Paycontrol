package com.dpworld.paycontrol.config;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuracion completa de la aplicacion. Todo valor sensible (secretos, refresh tokens,
 * api keys) llega por variable de entorno; nunca se versiona en el repositorio.
 */
@ConfigurationProperties(prefix = "paycontrol")
public record PaycontrolProperties(
        Auth auth,
        Turnstile turnstile,
        Graph graph,
        Integral integral,
        Gemini gemini,
        Correo correo,
        Rules rules,
        RateLimit rateLimit,
        Cors cors,
        Sync sync,
        Diagnostico diagnostico) {

    /** Sincronizacion incremental del espejo local con SharePoint. */
    public record Sync(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("300000") long intervaloMs,
            @DefaultValue("200") int tamanoPagina,
            @DefaultValue("0 30 3 * * *") String cronReconciliacion,
            /** Ejecuta una reconciliacion al arrancar y termina el proceso. Uso puntual. */
            @DefaultValue("false") boolean reconciliarAlArrancar) {
    }

    /** Autenticacion del usuario final. Intercambiable entre Firebase y Entra ID. */
    public record Auth(
            @DefaultValue("firebase") Provider provider,
            @DefaultValue("pe.dpworld.com,dpworld.com") List<String> allowedDomains,
            @DefaultValue("true") boolean requireMfa,
            @DefaultValue("true") boolean requireVerifiedEmail,
            Firebase firebase,
            Entra entra) {

        public enum Provider { FIREBASE, ENTRA }

        public record Firebase(
                String projectId,
                /** Ruta al JSON de service account. Alternativa a credentialsJson. */
                String credentialsPath,
                /** Contenido del JSON de service account (para entornos sin filesystem). */
                String credentialsJson) {
        }

        public record Entra(String issuerUri, String audience) {
        }
    }

    /** Cloudflare Turnstile: control antifraude exigido por el informe de seguridad. */
    public record Turnstile(
            @DefaultValue("true") boolean enabled,
            String secretKey,
            @DefaultValue("https://challenges.cloudflare.com/turnstile/v0/siteverify") String verifyUrl) {
    }

    /** Acceso a Microsoft Graph / SharePoint. */
    public record Graph(
            @DefaultValue("REFRESH_TOKEN") CredentialMode credentialMode,
            @DefaultValue("dpworld.onmicrosoft.com") String tenant,
            @DefaultValue("https://login.microsoftonline.com") String loginHost,
            @DefaultValue("https://graph.microsoft.com/v1.0") String graphBaseUrl,
            Sites sites,
            Lists lists,
            Mail mail,
            Directorio directorio,
            Map<String, RefreshTokenCredential> refreshTokens,
            ClientCredential clientCredential,
            @DefaultValue("PT30S") java.time.Duration connectTimeout,
            @DefaultValue("PT120S") java.time.Duration readTimeout) {

        public enum CredentialMode { REFRESH_TOKEN, CLIENT_CREDENTIALS }

        public record Sites(
                /** Site id compuesto que exige Graph: host,siteCollectionId,siteId */
                String anticiposSiteId,
                /** URL absoluta del sitio, necesaria para la API REST clasica de SharePoint. */
                String anticiposWebUrl,
                String cuentasSiteId,
                String cuentasWebUrl) {
        }

        /**
         * @param historico Historico_Anticipos: destino de los anticipos rendidos que se mueven
         *                  fuera de la lista de trabajo (docs/specs/migracion-historico.md)
         */
        public record Lists(String anticipos, String cuentas, String historico) {
        }

        /**
         * Buzon emisor. Vacio significa /me, valido solo en modo REFRESH_TOKEN. En modo
         * CLIENT_CREDENTIALS hay que indicar un buzon concreto porque no existe "usuario actual".
         */
        public record Mail(
                String remitente,
                @DefaultValue("") List<String> copiaFija,
                @DefaultValue("true") boolean guardarEnEnviados,
                @DefaultValue("true") boolean habilitado) {
        }

        /**
         * Busqueda de personas en el directorio de Entra ID, para elegir aprobadores.
         *
         * <p>El filtro por empresa acota la busqueda al personal de DP World Logistics: el
         * inquilino contiene cuentas de todo el grupo y sin acotar aparecen homonimos de
         * otras filiales, que es justo el error que se quiere evitar al asignar un aprobador.
         */
        public record Directorio(
                @DefaultValue("DP World Logistics") String empresa,
                @DefaultValue("25") int maxResultados) {
        }

        public record RefreshTokenCredential(String clientId, String scope, String refreshToken) {
        }

        public record ClientCredential(String clientId, String clientSecret) {
        }
    }

    /** Resolucion del campo Integral contra el libro Excel del cubo. */
    public record Integral(
            @DefaultValue("true") boolean enabled,
            String driveId,
            String itemId,
            /** Libro alternativo consultado cuando el primero no encuentra la referencia. */
            String fallbackDriveId,
            String fallbackItemId,
            @DefaultValue("Expo") String exportSheet,
            @DefaultValue("Impo") String importSheet,
            @DefaultValue("O") String lookupColumn,
            @DefaultValue("C") String resultColumn,
            // Estado del Integral en el cubo ("Activo" / "Cancelado"). Un documento puede tener
            // varias filas: las canceladas no valen y entre las demas manda la mas reciente.
            @DefaultValue("D") String statusColumn) {
    }

    /** Extraccion de datos de factura mediante Gemini. */
    public record Gemini(
            @DefaultValue("true") boolean enabled,
            String apiKey,
            @DefaultValue("gemini-3.5-flash-lite") String model,
            @DefaultValue("https://generativelanguage.googleapis.com/v1beta") String baseUrl,
            /** Tolerancia relativa admitida entre el importe del anticipo y el total facturado. */
            @DefaultValue("0.01") java.math.BigDecimal toleranciaRelativa,
            /** Tolerancia absoluta admitida, en la moneda del anticipo. */
            @DefaultValue("1.00") java.math.BigDecimal toleranciaAbsoluta,
            @DefaultValue("10") int maxArchivosPorEnvio,
            /** Facturas en PDF admitidas por envio una vez abiertos los comprimidos. */
            @DefaultValue("40") int maxDocumentosPorEnvio,
            @DefaultValue("15728640") long maxBytesPorArchivo,
            /** Tope del plan: llamadas por minuto. Las peticiones salen espaciadas para no rozarlo. */
            @DefaultValue("15") int llamadasPorMinuto,
            /** Tope del plan: llamadas por dia. Al agotarse se rinde sin lectura automatica. */
            @DefaultValue("500") int llamadasPorDia,
            /** Documentos que viajan en una misma llamada. */
            @DefaultValue("8") int documentosPorLlamada,
            /** Bytes maximos de una peticion, ya contando el crecimiento de base64. */
            @DefaultValue("14000000") long bytesPorLlamada,
            /** Intentos por llamada, contando el primero. */
            @DefaultValue("5") int reintentos,
            @DefaultValue("2000") long esperaBaseMs,
            @DefaultValue("60000") long esperaMaximaMs) {
    }

    /**
     * A quien se avisa de cada anticipo registrado.
     *
     * <p>Las casillas van en configuracion y no en el codigo porque cambian por reorganizaciones
     * internas, no por cambios de la aplicacion: quien reparte el trabajo de un area puede querer
     * otra lista manana sin que eso sea una version nueva.
     *
     * @param casillas    area normalizada (sin tildes, en mayusculas) -> casillas en copia
     * @param defecto     copia para las areas que no figuren en el mapa
     * @param paita       casillas que se anaden cuando la sede es Paita
     * @param sedePaita   como se escribe Paita en el campo Sede
     * @param incluirAgencia si la casilla de la agencia o beneficiario va en el «Para»
     */
    public record Correo(
            Map<String, List<String>> casillas,
            @DefaultValue("") List<String> defecto,
            @DefaultValue("") List<String> paita,
            @DefaultValue("PAI") String sedePaita,
            @DefaultValue("true") boolean incluirAgencia,
            /** Direccion de la aplicacion para los botones de los correos. */
            @DefaultValue("http://localhost:8081") String urlAplicacion,
            /** Rendicion de FFWD: a quien se mandan las facturas (punto 9 del 22/09/2026). */
            @DefaultValue("") List<String> rendicionFfwdPara,
            @DefaultValue("") List<String> rendicionFfwdCopia,
            /**
             * Si tiene valor, el correo de rendicion de FFWD va solo a esta direccion, marcado como
             * prueba y diciendo a quien habria ido. Para probar sin escribir a Contabilidad.
             */
            @DefaultValue("") String rendicionFfwdPruebaA) {

        public List<String> copiaDe(String area, String sede) {
            List<String> base = casillas == null ? null : casillas.get(Correo.normalizar(area));
            List<String> copia = new java.util.ArrayList<>(base == null ? defecto : base);
            boolean esCostos = "COSTOS".equals(Correo.normalizar(area));
            // El formulario guarda la sede como «PAI» (Sedes.OPCIONES). Hasta el 28/09/2026 aqui se
            // esperaba «PAITA» y la copia a Costos de Paita no salia nunca. Se aceptan las dos.
            String s = Correo.normalizar(sede);
            boolean esPaita = s.equals(Correo.normalizar(sedePaita)) || s.equals("PAI") || s.equals("PAITA");
            if (esCostos && esPaita) {
                copia.addAll(paita);
            }
            return copia.stream().filter(c -> c != null && !c.isBlank()).distinct().toList();
        }

        /** Las areas llegan de SharePoint escritas a mano: con tildes, sin ellas y en cualquier caja. */
        public static String normalizar(String valor) {
            if (valor == null) {
                return "";
            }
            String sinTildes = java.text.Normalizer.normalize(valor, java.text.Normalizer.Form.NFD)
                    .replaceAll("\\p{M}", "");
            return sinTildes.trim().toUpperCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
        }
    }

    /** Reglas de negocio portadas desde la Power App. */
    public record Rules(
            /** Correos con acceso al historial general. Sustituye a la lista fija de la Power App. */
            @DefaultValue("") List<String> adminEmails,
            /** Numero de anticipos sin rendir que bloquean nuevas solicitudes. */
            @DefaultValue("1") int maxPendientesSinRendir,
            /** Dias de gracia antes de que un anticipo sin factura cuente como pendiente. */
            @DefaultValue("15") int diasGraciaRendicion,
            /**
             * Amnistia: los anticipos anteriores a esta fecha no cuentan como pendientes.
             *
             * <p>Sin ella, activar la regla sobre el historico bloquearia de golpe a 38 de los
             * 44 usuarios. La deuda previa se regulariza aparte, mientras la regla solo vigila
             * lo que entra desde la puesta en marcha. Vacio = sin amnistia, cuenta todo.
             */
            java.time.LocalDate fechaCorteRendicion,
            @DefaultValue("true") boolean bloqueoActivo,
            @DefaultValue("America/Lima") String zonaHoraria,
            /** Hora de corte informada al usuario tras registrar la solicitud. */
            @DefaultValue("12:00") String horaCorte) {
    }

    public record RateLimit(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("120") int requestsPerMinutePerIp,
            @DefaultValue("20") int writesPerMinutePerUser,
            @DefaultValue("5") int solicitudesPerMinutePerUser) {
    }

    public record Cors(@DefaultValue("http://localhost:5173") List<String> allowedOrigins) {
    }

    /**
     * Acceso sin autenticar a los endpoints de diagnostico, restringido a la maquina local.
     *
     * <p>Existe para poder validar la integracion con Microsoft antes de tener operativo el
     * proveedor de identidad, sin lo cual las dos integraciones quedan bloqueadas la una por
     * la otra. Nunca debe activarse en un entorno accesible desde la red: aunque la
     * comprobacion de origen usa la direccion real del socket y no cabeceras falsificables,
     * sigue siendo una puerta sin autenticacion.
     */
    public record Diagnostico(@DefaultValue("false") boolean localSinAuth) {
    }
}
