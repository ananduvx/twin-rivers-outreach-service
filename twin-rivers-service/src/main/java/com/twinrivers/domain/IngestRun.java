package com.twinrivers.domain;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(
        name = "ingest_runs",
        indexes = @Index(
                name = "idx_ingest_tenant_completed",
                columnList = "tenant_id, completed_at"
        )
)
public class IngestRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "tenant_id", nullable = false, length = 100)
    public String tenantId;

    @Column(nullable = false, length = 30)
    public String status;

    public Instant startedAt;
    public Instant completedAt;

    public int membersRead;
    public int membersInserted;
    public int membersUpdated;
    public int membersUnchanged;
    public int claimsRead;
    public int claimsInserted;
    public int gapsClosed;

    @Column(length = 1000)
    public String errorMessage;
}
