package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    Page<AuditLog> findByActorEmailIgnoreCaseOrderByTsDesc(String actorEmail, Pageable pageable);

    Page<AuditLog> findByResultadoNotOrderByTsDesc(String resultado, Pageable pageable);
}
