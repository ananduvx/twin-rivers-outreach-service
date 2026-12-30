package com.twinrivers.domain;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(
        name = "outreach_outcomes",
        indexes = @Index(
                name = "idx_outcome_tenant_member",
                columnList = "tenant_id, member_key"
        )
)
public class OutreachOutcome {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "tenant_id", nullable = false, length = 100)
    public String tenantId;

    @Column(name = "member_key", nullable = false, length = 100)
    public String memberKey;

    @Column(nullable = false, length = 100)
    public String outcome;

    @Column(length = 150)
    public String actor;

    @Column(nullable = false)
    public Instant occurredAt;
}
