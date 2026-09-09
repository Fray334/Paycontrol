package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.Apelacion;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApelacionRepository extends JpaRepository<Apelacion, Long> {

    List<Apelacion> findByEmailUsuarioIgnoreCaseOrderByCreadoEnDesc(String emailUsuario);

    Page<Apelacion> findByEstadoOrderByCreadoEnAsc(String estado, Pageable pageable);

    boolean existsByEmailUsuarioIgnoreCaseAndEstado(String emailUsuario, String estado);
}
