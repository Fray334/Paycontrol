package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.FacturaExtraida;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FacturaExtraidaRepository extends JpaRepository<FacturaExtraida, Long> {

    List<FacturaExtraida> findByAnticipoSpIdOrderByCreadoEnDesc(Long anticipoSpId);

    List<FacturaExtraida> findByEnvioId(Long envioId);
}
