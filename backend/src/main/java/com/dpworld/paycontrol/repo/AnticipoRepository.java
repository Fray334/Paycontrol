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
     * <p>Un anticipo cuenta cuando su situacion es PENDIENTE_FACTURA (vista
     * {@code v_situacion_anticipo}: pagado y sin rendir, o devuelto a quien rinde con «En
     * revision»), supera el periodo de gracia, no tiene justificacion aceptada y es posterior a la
     * fecha de corte de la amnistia.
     *
     * <p>Antes se miraba la bandera {@code factura_subida}. 365 anticipos ya «Rendido a
     * contabilidad» la tienen en false porque su factura se gestiono fuera de la aplicacion, y
     * contaban como deuda. Tampoco distinguia lo pagado de lo que aun no lo esta: no se puede
     * exigir la factura de un pago que no se ha hecho.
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
    @Query(nativeQuery = true, value = """
            SELECT a.* FROM anticipo a
            JOIN v_situacion_anticipo s ON s.sp_id = a.sp_id
            WHERE (LOWER(a.email_usuario) = LOWER(:email)
                   OR LOWER(a.solicitante) IN (:nombres))
              AND s.situacion = 'PENDIENTE_FACTURA'
              -- El plazo de un saldo de particion corre desde la particion (V27), no desde la Fecha.
              AND s.inicio_plazo < :limite
              AND s.inicio_plazo >= :corte
              AND NOT EXISTS (
                  SELECT 1 FROM justificacion j
                  WHERE j.anticipo_sp_id = a.sp_id AND j.estado = 'ACEPTADA')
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
