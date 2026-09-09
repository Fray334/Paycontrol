package com.dpworld.paycontrol.repo;

import com.dpworld.paycontrol.domain.MsCredential;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MsCredentialRepository extends JpaRepository<MsCredential, String> {
}
