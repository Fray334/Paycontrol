package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.Anticipo;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnticipoRepository extends JpaRepository<Anticipo, Long> {

    /**
     * Anticipos que cuentan como pendientes de rendicion PARA UNA PERSONA.
     *
     * <p>Un anticipo cuenta cuando: no tiene factura, supera el periodo de gracia, no esta
     * anulado ni aplicado, no tiene justificacion aceptada y es posterior a la fecha de
     * corte de la amnistia.
     *
     * <p>La deuda se atribuye a dos personas, y solo a esas dos: quien lo registro
     * ({@code emailUsuario}) y el ejecutivo a cuyo nombre se pidio ({@code solicitante}).
     * Ambas quedan bloqueadas y ambas pueden rendirlo.
     *
     * <p><b>Los nombres que se pasan aqui son los del propio usuario</b>, resueltos por
     * {@link com.dpworld.paycontrol.service.IdentidadService}, nunca el ejecutivo elegido en el
     * formulario. La version anterior tomaba ese ultimo, y el efecto era que los descuidos de un
     * ejecutivo bloqueaban a cualquiera que intentase registrar a su nombre — incluso a quien no
     * tenia forma de rendirlos, porque rendir exige ser el titular.
     *
     * @param nombres nombres de ejecutivo del propio usuario; vacio si no es ejecutivo
     * @param corte   fecha de amnistia; use una fecha muy antigua para desactivarla
     */
    @Query("""
            SELECT a FROM Anticipo a
            WHERE (LOWER(a.emailUsuario) = LOWER(:email)
                   OR LOWER(a.solicitante) IN :nombres)
              AND a.facturaSubida = false
              AND a.fecha < :limite
              AND a.fecha >= :corte
              AND (a.estado IS NULL OR a.estado NOT IN ('Anulado', 'Aplicado'))
              AND NOT EXISTS (
                  SELECT 1 FROM Justificacion j
                  WHERE j.anticipoSpId = a.spId AND j.estado = 'ACEPTADA')
            ORDER BY a.fecha ASC
            """)
    List<Anticipo> pendientesDeRendicion(@Param("email") String email,
                                         @Param("nombres") Collection<String> nombres,
                                         @Param("limite") Instant limite,
                                         @Param("corte") Instant corte);

    @Query("SELECT COALESCE(MAX(a.spId), 0) FROM Anticipo a")
    long maxSpId();

    List<Anticipo> findBySpIdIn(List<Long> ids);
}
