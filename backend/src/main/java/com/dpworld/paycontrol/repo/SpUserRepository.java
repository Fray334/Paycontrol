package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.SitioSharePoint;
import com.dpworld.paycontrol.domain.SpUser;
import com.dpworld.paycontrol.domain.SpUserId;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpUserRepository extends JpaRepository<SpUser, SpUserId> {

    Optional<SpUser> findBySitioAndEmailIgnoreCase(SitioSharePoint sitio, String email);
}
