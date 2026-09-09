package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.SitioSharePoint;
import com.dpworld.paycontrol.domain.SpUser;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.repo.SpUserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Traduce correos a los identificadores internos que SharePoint exige en las columnas de
 * tipo persona (Aprobadores, Asignado_a).
 *
 * <p>La resolucion se cachea en base de datos porque es estable y cada consulta implica una
 * llamada de red. Un correo que no exista en el directorio se descarta con aviso en lugar de
 * abortar la solicitud: es preferible registrar el anticipo con un aprobador menos que
 * perder la solicitud del usuario.
 *
 * <p>Todo lo que sale de aqui va a la lista de anticipos, asi que se resuelve siempre contra
 * el sitio de anticipos. La cache se consulta con el sitio incluido en la clave: un id del
 * otro sitio designa a otra persona, no a esta.
 */
@Service
public class SpUserService {

    private static final Logger log = LoggerFactory.getLogger(SpUserService.class);

    private final SpUserRepository repository;
    private final SharePointRestClient sharePoint;

    public SpUserService(SpUserRepository repository, SharePointRestClient sharePoint) {
        this.repository = repository;
        this.sharePoint = sharePoint;
    }

    @Transactional
    public Optional<Integer> lookupId(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String clave = email.trim().toLowerCase(Locale.ROOT);

        Optional<SpUser> cacheado =
                repository.findBySitioAndEmailIgnoreCase(SitioSharePoint.ANTICIPOS, clave);
        if (cacheado.isPresent()) {
            return Optional.of(cacheado.get().getLookupId());
        }

        try {
            // ensureUser apunta al sitio de anticipos, de modo que el id devuelto pertenece
            // a esa numeracion y puede guardarse como tal.
            int id = sharePoint.ensureUser(clave);
            repository.save(new SpUser(SitioSharePoint.ANTICIPOS, clave, id, null));
            log.info("Usuario {} resuelto en el sitio de anticipos con id {}", clave, id);
            return Optional.of(id);
        } catch (Exception e) {
            log.warn("No se pudo resolver el usuario {} en SharePoint: {}", clave, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Consulta solo la cache, sin salir a la red.
     *
     * <p>Para pintar una lista: resolver contra SharePoint cada fila convertiria abrir una
     * pantalla en decenas de llamadas, y ademas daria de alta en el sitio a personas que
     * quiza solo se estaban revisando.
     */
    public Optional<Integer> lookupIdCacheado(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        return repository
                .findBySitioAndEmailIgnoreCase(SitioSharePoint.ANTICIPOS, email.trim().toLowerCase(Locale.ROOT))
                .map(SpUser::getLookupId);
    }

    /** Resuelve varios correos conservando el orden y omitiendo los que fallen. */
    public List<Integer> lookupIds(List<String> emails) {
        List<Integer> ids = new ArrayList<>();
        for (String email : emails) {
            lookupId(email).ifPresent(id -> {
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            });
        }
        return ids;
    }
}
