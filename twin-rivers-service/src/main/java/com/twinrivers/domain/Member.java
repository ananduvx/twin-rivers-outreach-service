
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
                @Index(
                        name = "idx_member_tenant_manager",
                        columnList = "tenant_id, care_manager"
                ),
                @Index(
                        name = "idx_member_tenant_risk",
                        columnList = "tenant_id, risk_tier"
                )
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

    @Column(name = "first_name")
    public String firstName;

    @Column(name = "last_name")
    public String lastName;

    // Retained for existing v1 golden records.
    public String sex;
    public Integer birthYear;

    @Column(name = "preferred_language")
    public String preferredLanguage;

    public String phone;

    @Column(name = "care_manager")
    public String careManager;

    @Column(name = "risk_tier")
    public Integer riskTier;

    @Column(columnDefinition = "text")
    public String openGaps;

    @Column(name = "last_contact_at")
    public Instant lastContactAt;

    @Column(name = "last_contact_outcome")
    public String lastContactOutcome;

    // Once true, ingestion must never automatically reset it to false.
    @Column(name = "outreach_opt_out", nullable = false)
    public boolean outreachOptOut = false;

    // Timestamp of the consent event, not the member snapshot.
    @Column(name = "outreach_consent_recorded_at")
    public Instant outreachConsentRecordedAt;

    @Column(name = "enrollment_status")
    public String enrollmentStatus;

    // V1 snapshot date or V2 sourceUpdatedAt.
    @Column(name = "source_event_at")
    public Instant sourceEventAt;

    @Column(name = "ingested_at")
    public Instant ingestedAt;

    @Column(name = "source_payload", columnDefinition = "text")
    public String sourcePayload;

    @Column(name = "updated_at")
    public Instant updatedAt;
}
