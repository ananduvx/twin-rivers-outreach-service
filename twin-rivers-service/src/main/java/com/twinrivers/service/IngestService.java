package com.twinrivers.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.twinrivers.domain.ClaimEvent;
import com.twinrivers.domain.IngestRun;
import com.twinrivers.domain.Member;
import com.twinrivers.repo.ClaimRepository;
import com.twinrivers.repo.IngestRunRepository;
import com.twinrivers.repo.MemberRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
public class IngestService {
    private static final Logger log = LoggerFactory.getLogger(IngestService.class);
    private static final Set<String> SUPPORTED_GAPS = Set.of("CBP", "COL-E");
    private static final Set<String> TRUE_VALUES = Set.of("y", "yes", "true", "1");

    private final ObjectMapper mapper;
    private final MemberRepository members;
    private final ClaimRepository claims;
    private final IngestRunRepository runs;

    @Value("${app.tenant-id}")
    private String tenant;

    @Value("${app.data-dir}")
    private String dataDir;

    public IngestService(
        ObjectMapper mapper,
        MemberRepository members,
        ClaimRepository claims,
        IngestRunRepository runs
    ) {
        this.mapper = mapper;
        this.members = members;
        this.claims = claims;
        this.runs = runs;
    }

    @Transactional
    public Map<String, Object> ingest() throws Exception {
        Instant started = Instant.now();
        IngestRun run = new IngestRun();
        run.tenantId = tenant;
        run.status = "RUNNING";
        run.startedAt = started;
        runs.save(run);

        int read = 0, inserted = 0, updated = 0, unchanged = 0;
        int claimRead = 0, claimInserted = 0, gapsClosed = 0;

        for (int page = 1; page <= 5; page++) {
            Path file = Path.of(dataDir, "members_page_" + page + ".json");
            JsonNode root = mapper.readTree(Files.readString(file));
            Instant snapshotAt = parseSnapshotDate(root.path("snapshot_date").asText(null));
            JsonNode data = root.path("data");

            if (!data.isArray()) {
                throw new IllegalStateException("Invalid member page: " + page);
            }

            for (JsonNode n : data) {
                read++;
                String key = requiredText(n, "member_key");

                Member member = members.findByTenantIdAndMemberKey(tenant, key)
                    .orElseGet(() -> {
                        Member m = new Member();
                        m.tenantId = tenant;
                        m.memberKey = key;
                        return m;
                    });

                boolean fresh = member.id == null;
                String payload = n.toString();
                boolean shouldUpdate = fresh;

                if (!fresh && snapshotAt != null) {
                    if (member.sourceEventAt == null
                        || snapshotAt.isAfter(member.sourceEventAt)) {
                        shouldUpdate = true;
                    } else if (snapshotAt.equals(member.sourceEventAt)) {
                        if (!payload.equals(member.sourcePayload)) {
                            throw new IllegalStateException(
                                "Conflicting member payloads for the same snapshot: " + key
                            );
                        }
                    }
                }

                // If the source provides no snapshot date, never overwrite an existing row
                // based only on arrival order.
                if (!shouldUpdate) {
                    unchanged++;
                    continue;
                }

                member.firstName = n.path("first_name").asText(null);
                member.lastName = n.path("last_name").asText(null);
                member.sex = n.path("sex").asText(null);
                member.birthYear = n.path("birth_year").isNumber()
                    ? n.path("birth_year").asInt() : null;
                member.preferredLanguage = n.path("preferred_language").asText(null);
                member.phone = n.path("phone").asText(null);
                member.careManager = n.path("care_manager").asText(null);
                member.riskTier = n.path("risk_tier").isNumber()
                    ? n.path("risk_tier").asInt() : null;
                member.openGaps = mapper.writeValueAsString(n.path("open_gaps"));

                // Business timestamp: do not substitute the export snapshot date here.
                member.lastContactAt = parseInstant(
                    n.path("last_contact_at").asText(null)
                );
                member.lastContactOutcome =
                    n.path("last_contact_outcome").asText(null);
                member.outreachOptOut =
                    isOptedOut(n.path("outreach_opt_out").asText(""));
                member.enrollmentStatus =
                    n.path("enrollment_status").asText("pending");

                member.sourceEventAt = snapshotAt;
                member.sourcePayload = payload;
                member.ingestedAt = Instant.now();
                member.updatedAt = Instant.now();

                members.save(member);
                if (fresh) inserted++; else updated++;
            }
        }

        JsonNode claimRoot = mapper.readTree(
            Files.readString(Path.of(dataDir, "recent_claims.json"))
        );
        if (!claimRoot.path("data").isArray()) {
            throw new IllegalStateException("Invalid recent_claims.json");
        }

        for (JsonNode c : claimRoot.path("data")) {
            claimRead++;
            String key = requiredText(c, "member_key");
            String code = requiredText(c, "code");
            String service = requiredText(c, "service_date");
            String received = requiredText(c, "received_date");
            String note = c.path("note").asText("");

            LocalDate serviceDate = LocalDate.parse(service);
            LocalDate receivedDate = LocalDate.parse(received);
            String fingerprint = sha256(
                tenant + "|" + key + "|" + code + "|" + service + "|" + received + "|" + note
            );

            if (!claims.existsByTenantIdAndFingerprint(tenant, fingerprint)) {
                ClaimEvent event = new ClaimEvent();
                event.tenantId = tenant;
                event.fingerprint = fingerprint;
                event.memberKey = key;
                event.code = code;
                event.serviceDate = serviceDate;
                event.receivedDate = receivedDate;
                event.note = note;
                event.reversal = note.toLowerCase(Locale.ROOT).contains("reversal");
                event.ingestedAt = Instant.now();
                claims.save(event);
                claimInserted++;
            }

            // Only the two supported gap codes can be closed by this feed.
            // Reversals are recorded but not applied without an original-claim reference.
            if (isGapClosure(note, code)) {
                Member member = members.findByTenantIdAndMemberKey(tenant, key)
                    .orElseThrow(() -> new IllegalStateException(
                        "Claim references unknown member: " + key
                    ));

                List<String> gaps = readGaps(member.openGaps);
                boolean removed = gaps.removeIf(g -> g.equalsIgnoreCase(code));
                if (removed) {
                    member.openGaps = mapper.writeValueAsString(gaps);
                    member.updatedAt = Instant.now();
                    members.save(member);
                    gapsClosed++;
                }
            }
        }

        run.status = "SUCCESS";
        run.completedAt = Instant.now();
        run.membersRead = read;
        run.membersInserted = inserted;
        run.membersUpdated = updated;
        run.membersUnchanged = unchanged;
        run.claimsRead = claimRead;
        run.claimsInserted = claimInserted;
        run.gapsClosed = gapsClosed;
        runs.save(run);

        log.info(
            "Ingestion completed tenant={} membersRead={} membersInserted={} membersUpdated={} claimsRead={} claimsInserted={} gapsClosed={}",
            tenant, read, inserted, updated, claimRead, claimInserted, gapsClosed
        );

        return Map.of(
            "tenantId", tenant,
            "membersRead", read,
            "membersInserted", inserted,
            "membersUpdated", updated,
            "membersUnchanged", unchanged,
            "claimsRead", claimRead,
            "claimsInserted", claimInserted,
            "gapsClosed", gapsClosed
        );
    }

    private boolean isGapClosure(String note, String code) {
        return "closes_gap".equalsIgnoreCase(note.trim())
            && SUPPORTED_GAPS.contains(code.toUpperCase(Locale.ROOT));
    }

    private List<String> readGaps(String json) throws Exception {
        if (json == null || json.isBlank() || "null".equals(json)) {
            return new ArrayList<>();
        }
        String[] values = mapper.readValue(json, String[].class);
        return new ArrayList<>(new LinkedHashSet<>(Arrays.asList(values)));
    }

    private boolean isOptedOut(String value) {
        return value != null
            && TRUE_VALUES.contains(value.trim().toLowerCase(Locale.ROOT));
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid last_contact_at: " + value, ex);
        }
    }

    private Instant parseSnapshotDate(String value) {
        if (value == null || value.isBlank()) return null;
        return LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText(null);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required field: " + field);
        }
        return value.trim();
    }

    private String sha256(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }
}
