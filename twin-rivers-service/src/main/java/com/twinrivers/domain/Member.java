package com.twinrivers.domain;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(
    name = "members",
    uniqueConstraints = @UniqueConstraint(
        name = "uk_member_tenant_key",
        columnNames = {"tenant_id", "member_key"}
    ),
    indexes = {
        @Index(name = "idx_member_tenant_manager", columnList = "tenant_id, care_manager"),
        @Index(name = "idx_member_tenant_risk", columnList = "tenant_id, risk_tier")
    }
)
public class Member {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "tenant_id", nullable = false, length = 100)
    public String tenantId;

    @Column(name = "member_key", nullable = false, length = 100)
    public String memberKey;

    public String firstName;
    public String lastName;
    public String sex;
    public Integer birthYear;
    public String preferredLanguage;
    public String phone;
    public String careManager;
    public Integer riskTier;

    @Column(columnDefinition = "text")
    public String openGaps;

    public Instant lastContactAt;
    public String lastContactOutcome;
    public boolean outreachOptOut;
    public String enrollmentStatus;

    // Version of the upstream member snapshot, not the contact timestamp.
    public Instant sourceEventAt;
    public Instant ingestedAt;

    @Column(columnDefinition = "text")
    public String sourcePayload;

    public Instant updatedAt;
}
