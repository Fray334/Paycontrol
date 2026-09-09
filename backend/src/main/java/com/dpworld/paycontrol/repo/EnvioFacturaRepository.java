package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.EnvioFactura;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EnvioFacturaRepository extends JpaRepository<EnvioFactura, Long> {

    List<EnvioFactura> findByAnticipoSpIdOrderByCreadoEnDesc(Long anticipoSpId);

    Optional<EnvioFactura> findByIdAndEmailUsuarioIgnoreCase(Long id, String emailUsuario);
}
