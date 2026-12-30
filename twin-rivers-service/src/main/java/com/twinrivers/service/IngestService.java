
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
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
public class IngestService {

    private static final Logger log =
            LoggerFactory.getLogger(IngestService.class);

    private static final Set<String> SUPPORTED_GAPS =
            Set.of("CBP", "COL-E");

    private static final Set<String> TRUE_VALUES =
            Set.of("y", "yes", "true", "1", "opted_out");

    private static final Instant V1_EXPORT_TIME =
            Instant.parse("2026-12-22T00:00:00Z");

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
            IngestRunRepository runs) {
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

        // Ingest V1 pages.
        for (int page = 1; page <= 5; page++) {
            Path file = Path.of(dataDir, "members_page_" + page + ".json");

            if (!Files.exists(file)) {
                continue;
            }

            JsonNode root = mapper.readTree(Files.readString(file));
            JsonNode data = root.path("data");

            if (!data.isArray()) {
                throw new IllegalStateException(
                        "Invalid V1 member page: " + page);
            }

            for (JsonNode node : data) {
                read++;

                MemberResult result =
                        mergeMember(node, false, V1_EXPORT_TIME);

                if (result == MemberResult.INSERTED) inserted++;
                else if (result == MemberResult.UPDATED) updated++;
                else unchanged++;
            }
        }

        // Ingest V2 pages and follow nextPage.
        Path v2File = Path.of(dataDir, "members_v2_page_1.json");

        if (Files.exists(v2File)) {
            Set<String> visitedPages = new HashSet<>();
            Path currentFile = v2File;
            Path base = Path.of(dataDir).toAbsolutePath().normalize();

            while (currentFile != null) {

                currentFile = currentFile.toAbsolutePath().normalize();

                if (!currentFile.startsWith(base)) {
                    throw new IllegalArgumentException(
                            "Invalid V2 page path");
                }

                if (!visitedPages.add(currentFile.toString())) {
                    throw new IllegalStateException(
                            "V2 pagination cycle detected");
                }

                JsonNode root =
                        mapper.readTree(Files.readString(currentFile));

                JsonNode data = root.path("data");

                if (!data.isArray()) {
                    throw new IllegalStateException(
                            "Invalid V2 member page");
                }

                for (JsonNode node : data) {
                    read++;

                    Instant sourceAt =
                            parseInstant(
                                    node.path("sourceUpdatedAt").asText(null));

                    if (sourceAt == null) {
                        throw new IllegalArgumentException(
                                "Missing V2 sourceUpdatedAt");
                    }

                    MemberResult result =
                            mergeMember(node, true, sourceAt);

                    if (result == MemberResult.INSERTED) inserted++;
                    else if (result == MemberResult.UPDATED) updated++;
                    else unchanged++;
                }

                JsonNode nextPage = root.path("nextPage");

                if (nextPage.isMissingNode()
                        || nextPage.isNull()
                        || nextPage.asText().isBlank()) {
                    break;
                }

                String next = nextPage.asText();

                Path nextFile = base.resolve(next).normalize();

                if (!nextFile.startsWith(base)) {
                    throw new IllegalArgumentException(
                            "Invalid V2 nextPage path");
                }

                if (!Files.exists(nextFile)) {
                    throw new IllegalStateException(
                            "Missing V2 next page: " + next);
                }

                currentFile = nextFile;
            }
        }

        // Ingest claims.
        JsonNode claimRoot = mapper.readTree(
                Files.readString(Path.of(dataDir, "recent_claims.json")));

        if (!claimRoot.path("data").isArray()) {
            throw new IllegalStateException(
                    "Invalid recent_claims.json");
        }

        for (JsonNode claim : claimRoot.path("data")) {
            claimRead++;

            String key =
                    normalizeKey(requiredText(claim, "member_key"));
            String code = requiredText(claim, "code");
            String service = requiredText(claim, "service_date");
            String received = requiredText(claim, "received_date");
            String note = claim.path("note").asText("");

            LocalDate serviceDate = LocalDate.parse(service);
            LocalDate receivedDate = LocalDate.parse(received);

            String fingerprint = sha256(
                    tenant + "|" + key + "|" + code + "|"
                            + service + "|" + received + "|" + note);

            if (!claims.existsByTenantIdAndFingerprint(
                    tenant, fingerprint)) {

                ClaimEvent event = new ClaimEvent();
                event.tenantId = tenant;
                event.fingerprint = fingerprint;
                event.memberKey = key;
                event.code = code;
                event.serviceDate = serviceDate;
                event.receivedDate = receivedDate;
                event.note = note;
                event.reversal = note.toLowerCase(Locale.ROOT)
                        .contains("reversal");
                event.ingestedAt = Instant.now();

                claims.save(event);
                claimInserted++;
            }

            if (isGapClosure(note, code)) {
                Member member = members
                        .findByTenantIdAndMemberKeyIgnoreCase(tenant, key)
                        .orElseThrow(() -> new IllegalStateException(
                                "Claim references unknown member: " + key));

                List<String> gaps = readGaps(member.openGaps);

                if (gaps.removeIf(g -> g.equalsIgnoreCase(code))) {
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
                "Ingestion completed tenant={} read={} inserted={} updated={} unchanged={}",
                tenant, read, inserted, updated, unchanged);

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

    private MemberResult mergeMember(
            JsonNode node,
            boolean v2,
            Instant sourceAt) throws Exception {

        String key = normalizeKey(
                requiredText(node, v2 ? "memberId" : "member_key"));

        Optional<Member> existing =
                members.findByTenantIdAndMemberKeyIgnoreCase(tenant, key);

        Member member = existing.orElseGet(() -> {
            Member fresh = new Member();
            fresh.tenantId = tenant;
            fresh.memberKey = key;
            return fresh;
        });

        boolean fresh = member.id == null;
        String payload = node.toString();

        boolean existingIsV2 =
                !fresh && isV2Payload(member.sourcePayload);

        boolean incomingIsOlder =
                !fresh
                        && member.sourceEventAt != null
                        && sourceAt.isBefore(member.sourceEventAt);

        boolean sameTimestamp =
                !fresh
                        && Objects.equals(sourceAt, member.sourceEventAt);

        boolean samePayload =
                sameTimestamp
                        && Objects.equals(payload, member.sourcePayload);

        // Ignore older source records. They must never overwrite newer data.
        // Still process an incoming opt-out as a safety override.
        boolean incomingOptOut = readOptOut(node, v2);

        if (incomingIsOlder) {
            if (incomingOptOut && !member.outreachOptOut) {
                member.outreachOptOut = true;
                member.updatedAt = Instant.now();
                member.ingestedAt = Instant.now();
                members.save(member);
                return MemberResult.UPDATED;
            }

            return MemberResult.UNCHANGED;
        }

        // Same timestamp and same source version with different data is invalid.
        if (sameTimestamp && !samePayload && v2 == existingIsV2) {
            throw new IllegalStateException(
                    "Conflicting member payloads for the same source timestamp: "
                            + key);
        }

        // Newer timestamp wins. V2 wins equal timestamps against V1.
        boolean shouldUpdate =
                fresh
                        || member.sourceEventAt == null
                        || sourceAt.isAfter(member.sourceEventAt)
                        || (sameTimestamp && v2 && !existingIsV2);

        boolean existingOptOut = member.outreachOptOut;

        if (!shouldUpdate && !incomingOptOut) {
            return MemberResult.UNCHANGED;
        }

        if (shouldUpdate) {

            if (v2) {
                member.firstName = text(node, "name", "given");
                member.lastName = text(node, "name", "family");
                member.preferredLanguage =
                        node.path("language").asText(null);
                member.phone = text(node, "contact", "phone");
                member.careManager =
                        text(node, "assignment", "careManager");
                member.riskTier = integer(node, "riskTier");
                member.openGaps = json(node.path("openGaps"));

                member.lastContactAt =
                        parseInstant(text(node, "lastContact", "at"));

                member.lastContactOutcome =
                        text(node, "lastContact", "outcome");

                member.enrollmentStatus =
                        text(node, "enrollment", "status");

                // Preserve sex and birthYear from the existing V1 record.

            } else {
                member.firstName =
                        node.path("first_name").asText(null);
                member.lastName =
                        node.path("last_name").asText(null);
                member.sex = node.path("sex").asText(null);
                member.birthYear = integer(node, "birth_year");
                member.preferredLanguage =
                        node.path("preferred_language").asText(null);
                member.phone = node.path("phone").asText(null);
                member.careManager =
                        node.path("care_manager").asText(null);
                member.riskTier = integer(node, "risk_tier");
                member.openGaps = json(node.path("open_gaps"));

                member.lastContactAt =
                        parseInstant(
                                node.path("last_contact_at").asText(null));

                member.lastContactOutcome =
                        node.path("last_contact_outcome").asText(null);

                member.enrollmentStatus =
                        node.path("enrollment_status").asText("pending");
            }

            member.sourceEventAt = sourceAt;
            member.sourcePayload = payload;
        }

        // An opt-out is permanent and cannot be reversed by a later grant.
        if (incomingOptOut || existingOptOut) {
            member.outreachOptOut = true;
        }

        if (v2) {
            Instant consentAt = parseInstant(
                    text(node, "consent", "outreach", "recordedAt"));

            if (consentAt != null
                    && (member.outreachConsentRecordedAt == null
                    || consentAt.isAfter(
                    member.outreachConsentRecordedAt))) {
                member.outreachConsentRecordedAt = consentAt;
            }
        }

        member.ingestedAt = Instant.now();
        member.updatedAt = Instant.now();

        members.save(member);

        return fresh
                ? MemberResult.INSERTED
                : MemberResult.UPDATED;
    }


    private boolean isV2Payload(String payload) {
        if (payload == null || payload.isBlank()) {
            return false;
        }

        try {
            return mapper.readTree(payload).has("memberId");
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean readOptOut(JsonNode node, boolean v2) {
        if (v2) {
            String status =
                    text(node, "consent", "outreach", "status");

            return "revoked".equalsIgnoreCase(status)
                    || "opted_out".equalsIgnoreCase(status);
        }

        return isOptedOut(
                node.path("outreach_opt_out").asText(""));
    }

    private String normalizeKey(String key) {
        return key.trim().toUpperCase(Locale.ROOT);
    }

    private String text(JsonNode node, String... fields) {
        JsonNode current = node;

        for (String field : fields) {
            current = current.path(field);
        }

        return current.isMissingNode() || current.isNull()
                ? null : current.asText(null);
    }

    private Integer integer(JsonNode node, String field) {
        return node.path(field).isNumber()
                ? node.path(field).asInt() : null;
    }

    private String json(JsonNode node) throws Exception {
        return node.isMissingNode() || node.isNull()
                ? null : mapper.writeValueAsString(node);
    }

    private boolean isGapClosure(String note, String code) {
        return "closes_gap".equalsIgnoreCase(note.trim())
                && SUPPORTED_GAPS.contains(
                code.toUpperCase(Locale.ROOT));
    }

    private List<String> readGaps(String json) throws Exception {
        if (json == null || json.isBlank() || "null".equals(json)) {
            return new ArrayList<>();
        }

        String[] values = mapper.readValue(json, String[].class);

        return new ArrayList<>(
                new LinkedHashSet<>(Arrays.asList(values)));
    }

    private boolean isOptedOut(String value) {
        return value != null
                && TRUE_VALUES.contains(
                value.trim().toLowerCase(Locale.ROOT));
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(
                    "Invalid timestamp: " + value, ex);
        }
    }

    private String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText(null);

        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "Missing required field: " + field);
        }

        return value.trim();
    }

    private String sha256(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));

        return HexFormat.of().formatHex(digest);
    }

    private enum MemberResult {
        INSERTED,
        UPDATED,
        UNCHANGED
    }
}
