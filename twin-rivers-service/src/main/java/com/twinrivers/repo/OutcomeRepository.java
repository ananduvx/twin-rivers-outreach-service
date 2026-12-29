package com.twinrivers.repo;

import com.twinrivers.domain.OutreachOutcome;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OutcomeRepository extends JpaRepository<OutreachOutcome, Long> {
    long countByTenantId(String tenantId);
}
