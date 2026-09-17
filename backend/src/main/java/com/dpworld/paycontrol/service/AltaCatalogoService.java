package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.repo.CatalogoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Alta de beneficiarios y clientes en LISTA DE CUENTAS BANCARIAS desde la aplicacion.
 *
 * <p>Esa lista no es una tabla por filas: son catalogos independientes apilados en columnas. Un
 * beneficiario ocupa Title (razon social) y field_1 (RUC); un cliente, Cliente_4. Hasta ahora se
 * daban de alta a mano buscando la primera celda libre de esas columnas, y eso es lo que se
 * reproduce: se escribe en el primer elemento vacio despues del ultimo ocupado, o en uno nuevo si
 * no queda ninguno. Asi el orden de la lista sigue siendo el de alta.
 *
 * <p>Lo puede hacer cualquier usuario de la aplicacion. No es un control de calidad: Tesoreria y
 * Contabilidad revisan beneficiario y cliente antes de pagar. Lo que si se impide es duplicar
 * (misma razon social, mismo RUC o mismo cliente), que es el error que ensucia el catalogo.
 *
 * <p>SharePoint primero y espejo despues, para que se pueda elegir en el formulario al momento
 * sin esperar a la sincronizacion.
 */
@Service
public class AltaCatalogoService {

    private static final Logger log = LoggerFactory.getLogger(AltaCatalogoService.class);

    private static final Pattern RUC = Pattern.compile("\\d{11}");
    private static final Pattern TEXTO = Pattern.compile("[\\p{L}\\p{N} .,&'()/\\-°ºª#+]+");

    private static final String COL_BENEFICIARIO = "Title";
    private static final String COL_RUC = "field_1";
    private static final String COL_CLIENTE = "Cliente_4";

    private final SharePointListClient listClient;
    private final CatalogoRepository catalogos;
    private final JdbcClient jdbc;
    private final AuditService audit;

    public AltaCatalogoService(SharePointListClient listClient, CatalogoRepository catalogos,
                               JdbcClient jdbc, AuditService audit) {
        this.listClient = listClient;
        this.catalogos = catalogos;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /** @param filaNueva si no quedaba ningun hueco y hubo que crear un elemento */
    public record Alta(String tipo, String valor, long elementoSharePoint, boolean filaNueva) {
    }

    private record Hueco(long id, boolean nuevo) {
    }

    // synchronized: dos altas simultaneas elegirian el mismo hueco. Hay una sola instancia del
    // backend; con varias habria que llevar este cerrojo a la base de datos.
    public synchronized Alta agregarBeneficiario(String razonSocial, String ruc, AuthenticatedUser usuario) {
        String titulo = limpiar(razonSocial);
        String rucLimpio = ruc == null ? "" : ruc.replaceAll("\\s", "");
        if (titulo.length() < 3 || titulo.length() > 255 || !TEXTO.matcher(titulo).matches()) {
            throw new ReglaNegocioException("razonSocial", "Razón social no válida");
        }
        if (!RUC.matcher(rucLimpio).matches()) {
            throw new ReglaNegocioException("ruc", "El RUC debe tener 11 dígitos");
        }
        catalogos.beneficiarioPorTitulo(titulo).ifPresent(b -> {
            throw new ReglaNegocioException("razonSocial", "«" + b.titulo() + "» ya está en la lista"
                    + (b.ruc() == null ? "" : " con RUC " + b.ruc()));
        });
        jdbc.sql("SELECT titulo FROM beneficiario WHERE activo AND ruc = :ruc LIMIT 1")
                .param("ruc", rucLimpio)
                .query(String.class)
                .optional()
                .ifPresent(t -> {
                    throw new ReglaNegocioException("ruc", "El RUC " + rucLimpio + " ya está registrado para «" + t + "»");
                });

        Hueco hueco = escribirEnHueco(List.of(COL_BENEFICIARIO, COL_RUC),
                Map.of(COL_BENEFICIARIO, titulo, COL_RUC, rucLimpio));

        jdbc.sql("""
                        INSERT INTO beneficiario (sp_item_id, titulo, ruc, activo)
                        VALUES (:item, :titulo, :ruc, TRUE)
                        ON CONFLICT (LOWER(TRIM(titulo))) DO UPDATE SET
                            ruc = EXCLUDED.ruc,
                            sp_item_id = EXCLUDED.sp_item_id,
                            activo = TRUE,
                            actualizado_en = NOW()
                        """)
                .param("item", hueco.id())
                .param("titulo", titulo)
                .param("ruc", rucLimpio)
                .update();

        audit.ok(usuario.email(), "CATALOGO_BENEFICIARIO_AGREGADO", "cuentas/" + hueco.id(),
                Map.of("titulo", titulo, "ruc", rucLimpio, "filaNueva", hueco.nuevo()));
        log.info("Beneficiario '{}' ({}) agregado por {} en el elemento {} de la lista de cuentas",
                titulo, rucLimpio, usuario.email(), hueco.id());
        return new Alta("BENEFICIARIO", titulo, hueco.id(), hueco.nuevo());
    }

    /**
     * Registra un cliente como {@code "RUC - RAZON SOCIAL"} en Cliente_4, que es la forma mas
     * repetida entre los clientes que ya tienen RUC en la lista. El RUC evita el duplicado mas
     * comun: la misma empresa escrita de otra manera.
     */
    public synchronized Alta agregarCliente(String razonSocial, String ruc, AuthenticatedUser usuario) {
        String nombre = limpiar(razonSocial);
        String rucLimpio = ruc == null ? "" : ruc.replaceAll("\\s", "");
        if (nombre.length() < 2 || nombre.length() > 240 || !TEXTO.matcher(nombre).matches()) {
            throw new ReglaNegocioException("razonSocial", "Razón social no válida");
        }
        if (!RUC.matcher(rucLimpio).matches()) {
            throw new ReglaNegocioException("ruc", "El RUC debe tener 11 dígitos");
        }
        String valor = rucLimpio + " - " + nombre;

        // Un cliente antiguo puede estar escrito solo con la razon social, o con el RUC delante o
        // detras: cualquiera de las tres formas cuenta como el mismo cliente.
        jdbc.sql("""
                        SELECT valor FROM catalogo_valor
                        WHERE tipo = 'CLIENTE' AND activo
                          AND (valor LIKE '%' || :ruc || '%'
                               OR LOWER(TRIM(valor)) = LOWER(:nombre)
                               OR LOWER(TRIM(valor)) = LOWER(:valor))
                        LIMIT 1
                        """)
                .param("ruc", rucLimpio)
                .param("nombre", nombre)
                .param("valor", valor)
                .query(String.class)
                .optional()
                .ifPresent(existente -> {
                    throw new ReglaNegocioException("ruc", "Ese cliente ya está en la lista como «" + existente + "»");
                });

        Hueco hueco = escribirEnHueco(List.of(COL_CLIENTE), Map.of(COL_CLIENTE, valor));

        jdbc.sql("""
                        INSERT INTO catalogo_valor (tipo, valor) VALUES ('CLIENTE', :valor)
                        ON CONFLICT (tipo, LOWER(TRIM(valor))) DO UPDATE SET activo = TRUE, actualizado_en = NOW()
                        """)
                .param("valor", valor)
                .update();

        audit.ok(usuario.email(), "CATALOGO_CLIENTE_AGREGADO", "cuentas/" + hueco.id(),
                Map.of("cliente", valor, "filaNueva", hueco.nuevo()));
        log.info("Cliente '{}' agregado por {} en el elemento {} de la lista de cuentas",
                valor, usuario.email(), hueco.id());
        return new Alta("CLIENTE", valor, hueco.id(), hueco.nuevo());
    }

    /**
     * Escribe en el primer elemento con todas las columnas vacias que este despues del ultimo
     * ocupado; si no hay, crea uno. Antes de escribir se relee el hueco por si alguien lo lleno a
     * mano en SharePoint entretanto.
     */
    private Hueco escribirEnHueco(List<String> columnas, Map<String, Object> campos) {
        long ultimoOcupado = 0;
        TreeSet<Long> vacios = new TreeSet<>();
        String siguiente = null;
        do {
            SharePointListClient.Pagina pagina = listClient.listarCuentasConCampos(columnas, siguiente);
            for (JsonNode item : pagina.elementos()) {
                long id = Long.parseLong(item.path("id").asText());
                if (vacio(item.path("fields"), columnas)) {
                    vacios.add(id);
                } else {
                    ultimoOcupado = Math.max(ultimoOcupado, id);
                }
            }
            siguiente = pagina.siguienteEnlace();
        } while (siguiente != null && !siguiente.isBlank());

        Long candidato = vacios.higher(ultimoOcupado);
        if (candidato != null) {
            JsonNode actual = listClient.obtenerCuenta(candidato);
            if (actual != null && vacio(actual.path("fields"), columnas)) {
                listClient.actualizarCuenta(candidato, campos);
                return new Hueco(candidato, false);
            }
        }
        return new Hueco(listClient.crearCuenta(campos), true);
    }

    private static boolean vacio(JsonNode campos, List<String> columnas) {
        return columnas.stream().allMatch(c -> campos.path(c).asText("").isBlank());
    }

    private static String limpiar(String texto) {
        return texto == null ? "" : texto.trim().replaceAll("\\s+", " ");
    }
}
