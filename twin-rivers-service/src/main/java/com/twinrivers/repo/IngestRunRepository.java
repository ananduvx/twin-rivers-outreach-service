package com.twinrivers.repo;

import com.twinrivers.domain.IngestRun;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IngestRunRepository extends JpaRepository<IngestRun, Long> {
    Optional<IngestRun> findFirstByTenantIdAndStatusOrderByCompletedAtDesc(
            String tenantId, String status
    );
}
