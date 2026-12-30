package com.twinrivers.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(
        name = "claim_events",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_claim_tenant_fingerprint",
                columnNames = {"tenant_id", "event_fingerprint"}
        ),
        indexes = @Index(
                name = "idx_claim_tenant_member",
                columnList = "tenant_id, member_key"
        )
)
public class ClaimEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "tenant_id", nullable = false, length = 100)
    public String tenantId;

    @Column(name = "event_fingerprint", nullable = false, length = 64)
    public String fingerprint;

    @Column(name = "member_key", nullable = false, length = 100)
    public String memberKey;

    @Column(nullable = false, length = 50)
    public String code;

    public LocalDate serviceDate;
    public LocalDate receivedDate;

    @Column(length = 500)
    public String note;

    public boolean reversal;
    public Instant ingestedAt;
}
