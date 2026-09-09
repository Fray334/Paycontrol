package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.Bloqueo;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BloqueoRepository extends JpaRepository<Bloqueo, Long> {

    List<Bloqueo> findByEmailUsuarioIgnoreCaseAndActivoTrue(String emailUsuario);

    Page<Bloqueo> findByActivoTrueOrderByCreadoEnDesc(Pageable pageable);

    boolean existsByEmailUsuarioIgnoreCaseAndActivoTrue(String emailUsuario);
}
