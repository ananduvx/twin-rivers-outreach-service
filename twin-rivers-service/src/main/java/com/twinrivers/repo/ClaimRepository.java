package com.twinrivers.repo;

import com.twinrivers.domain.ClaimEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ClaimRepository extends JpaRepository<ClaimEvent, Long> {
    long countByTenantId(String tenantId);

    boolean existsByTenantIdAndFingerprint(String tenantId, String fingerprint);
}
