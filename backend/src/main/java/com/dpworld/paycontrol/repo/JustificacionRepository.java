package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.Justificacion;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JustificacionRepository extends JpaRepository<Justificacion, Long> {

    List<Justificacion> findByAnticipoSpIdOrderByCreadoEnDesc(Long anticipoSpId);

    List<Justificacion> findByEmailUsuarioIgnoreCaseAndEstado(String emailUsuario, String estado);

    Page<Justificacion> findByEstadoOrderByCreadoEnAsc(String estado, Pageable pageable);

    boolean existsByAnticipoSpIdAndEstadoIn(Long anticipoSpId, List<String> estados);
}
