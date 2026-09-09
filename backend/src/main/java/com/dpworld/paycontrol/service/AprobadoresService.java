package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.repo.CatalogoRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Determina quien debe aprobar un anticipo, reemplazando al flujo 'Actualizar_aprobadores'.
 *
 * <h2>El orden de la cadena es la jerarquia</h2>
 *
 * La columna Aprobadores de la lista es multivalor y se llena de izquierda a derecha, y esa
 * posicion <strong>significa algo</strong>: a mas a la derecha, mas jerarquia.
 *
 * <pre>
 *   posicion 1        posicion 2        posicion 3        posicion N
 *   ejecutivo del  →  aprobador de   →  aprobador de   →  ...
 *   solicitante       orden 1           orden 2           orden mayor
 *   (menor jerarquia)                                     (mayor jerarquia)
 * </pre>
 *
 * De ahi que aqui se use un {@link LinkedHashSet} y que la consulta de aprobadores fijos
 * lleve {@code ORDER BY orden}: reordenar la lista no es un detalle de presentacion, cambia
 * quien aprueba antes que quien. El campo {@code orden} de {@code aprobador_regla} es lo que
 * un administrador manipula para expresar esa jerarquia.
 *
 * <p>A diferencia del flujo original, donde los correos estaban escritos dentro de cada
 * accion, aqui salen de la tabla {@code aprobador_regla} y admiten tramos por importe.
 *
 * <p><strong>Repeticiones.</strong> El conjunto descarta duplicados, asi que si el ejecutivo
 * del solicitante figura ademas como aprobador fijo, aparece una sola vez y en la primera
 * posicion, la de menor jerarquia. Es deliberado —una columna de persona no admite a alguien
 * dos veces— pero conviene saberlo al configurar: dar de alta como aprobador de mayor rango a
 * quien ya es el ejecutivo del area no lo sube en la cadena.
 */
@Service
public class AprobadoresService {

    private static final Logger log = LoggerFactory.getLogger(AprobadoresService.class);

    private final CatalogoRepository catalogos;
    private final SpUserService spUsers;

    public AprobadoresService(CatalogoRepository catalogos, SpUserService spUsers) {
        this.catalogos = catalogos;
        this.spUsers = spUsers;
    }

    /**
     * @param correos cadena completa de aprobadores, en orden
     * @param lookupIds los mismos, ya traducidos a identificadores de SharePoint
     * @param asignadoA responsable inicial; vacio si no se pudo resolver el ejecutivo
     */
    public record Cadena(List<String> correos, List<Integer> lookupIds, Optional<Integer> asignadoA,
                         Optional<String> ejecutivoEmail) {
    }

    /**
     * @param solicitante nombre del ejecutivo tal como figura en el catalogo
     * @param areaClave clave de aprobacion de la subarea (DRY, REEFER, COSTOS, ...)
     * @param importe usado para seleccionar el tramo de aprobadores
     */
    public Cadena resolver(String solicitante, String areaClave, BigDecimal importe) {
        LinkedHashSet<String> correos = new LinkedHashSet<>();

        Optional<CatalogoRepository.Ejecutivo> ejecutivo =
                catalogos.ejecutivoPorNombreYArea(solicitante, areaClave);

        if (ejecutivo.isEmpty()) {
            log.warn("No se encontro ejecutivo '{}' para el area '{}'; la cadena queda sin responsable inicial",
                    solicitante, areaClave);
        } else if (ejecutivo.get().email() != null && !ejecutivo.get().email().isBlank()) {
            correos.add(ejecutivo.get().email().trim().toLowerCase(java.util.Locale.ROOT));
        }

        List<String> fijos = catalogos.aprobadoresDe(areaClave, importe == null ? BigDecimal.ZERO : importe);
        if (fijos.isEmpty()) {
            log.warn("No hay aprobadores configurados para el area '{}'", areaClave);
        }
        fijos.forEach(c -> correos.add(c.trim().toLowerCase(java.util.Locale.ROOT)));

        List<String> ordenados = new ArrayList<>(correos);
        List<Integer> ids = spUsers.lookupIds(ordenados);

        Optional<String> ejecutivoEmail = ejecutivo
                .map(CatalogoRepository.Ejecutivo::email)
                .filter(e -> e != null && !e.isBlank())
                .map(e -> e.trim().toLowerCase(java.util.Locale.ROOT));

        Optional<Integer> asignado = ejecutivoEmail.flatMap(spUsers::lookupId);

        // Se deja constancia del correo Y del numero: el fallo que motivo esta traza no era un
        // error sino un dato plausible, un id valido que designaba a otra persona, y sin ver
        // ambos lados de la traduccion no habia forma de notarlo en los registros.
        log.info("Cadena de aprobacion de '{}' en el area {}: asignado a {} (id {}), aprobadores {} -> ids {}",
                solicitante, areaClave, ejecutivoEmail.orElse("nadie"),
                asignado.map(String::valueOf).orElse("sin resolver"), ordenados, ids);

        return new Cadena(ordenados, ids, asignado, ejecutivoEmail);
    }
}
