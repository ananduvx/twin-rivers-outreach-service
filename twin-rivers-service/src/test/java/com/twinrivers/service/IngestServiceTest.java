
package com.twinrivers.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.twinrivers.domain.ClaimEvent;
import com.twinrivers.domain.IngestRun;
import com.twinrivers.domain.Member;
import com.twinrivers.repo.ClaimRepository;
import com.twinrivers.repo.IngestRunRepository;
import com.twinrivers.repo.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IngestServiceTest {

    private final Map<String, Member> memberStore = new HashMap<>();
    private final Set<String> claimStore = new HashSet<>();
    private final AtomicLong ids = new AtomicLong();

    @TempDir
    Path dataDir;

    private MemberRepository members;
    private ClaimRepository claims;
    private IngestRunRepository runs;
    private IngestService service;

    private static void setField(
            Object target, String name, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @BeforeEach
    void setUp() throws Exception {
        memberStore.clear();
        claimStore.clear();
        ids.set(0);

        members = mock(MemberRepository.class);
        claims = mock(ClaimRepository.class);
        runs = mock(IngestRunRepository.class);

        when(members.findByTenantIdAndMemberKeyIgnoreCase(
                eq("tenant-a"), anyString()))
                .thenAnswer(i ->
                        Optional.ofNullable(
                                memberStore.get(i.getArgument(1))));

        when(members.save(any(Member.class))).thenAnswer(i -> {
            Member member = i.getArgument(0);

            if (member.id == null) {
                member.id = ids.incrementAndGet();
            }

            memberStore.put(member.memberKey, member);
            return member;
        });

        when(claims.existsByTenantIdAndFingerprint(
                eq("tenant-a"), anyString()))
                .thenAnswer(i ->
                        claimStore.contains(i.getArgument(1)));

        when(claims.save(any(ClaimEvent.class))).thenAnswer(i -> {
            ClaimEvent claim = i.getArgument(0);
            claimStore.add(claim.fingerprint);
            return claim;
        });

        when(runs.save(any(IngestRun.class)))
                .thenAnswer(i -> i.getArgument(0));

        service = new IngestService(
                new ObjectMapper(), members, claims, runs);

        setField(service, "tenant", "tenant-a");
        setField(service, "dataDir", dataDir.toString());

        writeFeed("2026-12-28", "[]", "[]");
    }

    @Test
    void insertsMemberAndMapsLastContactSeparatelyFromSnapshotDate()
            throws Exception {

        String member = member(
                "SYN-1",
                "2026-12-20T10:00:00Z",
                "[\"CBP\"]",
                "n");

        writeFeed("2026-12-28", "[" + member + "]", "[]");

        Map<String, Object> result = service.ingest();

        assertEquals(1, result.get("membersInserted"));
        assertEquals(
                "2026-12-22T00:00:00Z",
                memberStore.get("SYN-1").sourceEventAt.toString()
        );

        assertEquals(1, result.get("membersRead"));
    }

    @Test
    void replayIsIdempotentAndDoesNotInsertDuplicateMembersOrClaims()
            throws Exception {

        writeFeed(
                "2026-12-28",
                "[" + member(
                        "SYN-1", "", "[\"CBP\"]", "n") + "]",
                "[{\"member_key\":\"SYN-1\",\"code\":\"CBP\","
                        + "\"service_date\":\"2026-12-24\","
                        + "\"received_date\":\"2026-12-25\","
                        + "\"note\":\"closes_gap\"}]");

        service.ingest();

        Map<String, Object> replay = service.ingest();

        assertEquals(1, memberStore.size());
        assertEquals(1, claimStore.size());

        assertEquals(1, replay.get("membersUnchanged"));
        assertEquals(0, replay.get("membersInserted"));
        assertEquals(0, replay.get("claimsInserted"));

        assertEquals("[]", memberStore.get("SYN-1").openGaps);
    }

    @Test
    void olderSnapshotDoesNotOverwriteNewerMemberData() throws Exception {

        writeFeed(
                "2026-12-28",
                "[" + member("SYN-1", "", "[\"CBP\"]", "n") + "]",
                "[]"
        );

        service.ingest();

        Member saved = memberStore.get("SYN-1");

        // Simulate a newer source record already stored.
        saved.sourceEventAt = java.time.Instant.parse("2026-12-28T00:00:00Z");
        saved.sourcePayload = "{\"memberId\":\"SYN-1\"}";
        saved.openGaps = "[\"CBP\"]";

        memberStore.put("SYN-1", saved);

        writeFeed(
                "2026-12-27",
                "[" + member("SYN-1", "", "[\"COL-E\"]", "yes") + "]",
                "[]"
        );

        Map<String, Object> result = service.ingest();

        assertEquals("[\"CBP\"]", saved.openGaps);
        assertTrue(saved.outreachOptOut);

        assertEquals(
                "2026-12-28T00:00:00Z",
                saved.sourceEventAt.toString()
        );

        assertEquals(1, result.get("membersUpdated"));
    }

    @Test
    void sameSnapshotWithDifferentPayloadIsRejected()
            throws Exception {

        writeFeed(
                "2026-12-28",
                "[" + member(
                        "SYN-1", "", "[\"CBP\"]", "n") + "]",
                "[]");

        service.ingest();

        writeFeed(
                "2026-12-28",
                "[" + member(
                        "SYN-1", "", "[\"COL-E\"]", "n") + "]",
                "[]");

        assertThrows(
                IllegalStateException.class,
                () -> service.ingest());
    }

    @Test
    void closesOnlySupportedGapForClosingClaim()
            throws Exception {

        writeFeed(
                "2026-12-28",
                "[" + member(
                        "SYN-1", "", "[\"CBP\",\"COL-E\"]", "n") + "]",
                "[{\"member_key\":\"SYN-1\",\"code\":\"CBP\","
                        + "\"service_date\":\"2026-12-24\","
                        + "\"received_date\":\"2026-12-25\","
                        + "\"note\":\"closes_gap\"}]");

        Map<String, Object> result = service.ingest();

        assertEquals(
                "[\"COL-E\"]",
                memberStore.get("SYN-1").openGaps);

        assertEquals(1, result.get("gapsClosed"));
    }

    @Test
    void missingMemberKeyIsRejected() throws Exception {

        writeFeed(
                "2026-12-28",
                "[{\"first_name\":\"No Key\"}]",
                "[]");

        assertThrows(
                IllegalArgumentException.class,
                () -> service.ingest());
    }

    private String member(
            String key,
            String lastContact,
            String gaps,
            String optOut) {

        return "{\"member_key\":\"" + key
                + "\",\"first_name\":\"Test\""
                + ",\"last_name\":\"Member\""
                + ",\"care_manager\":\"Chandra P.\""
                + ",\"risk_tier\":3"
                + ",\"open_gaps\":" + gaps
                + ",\"last_contact_at\":"
                + (lastContact.isBlank()
                ? "null"
                : "\"" + lastContact + "\"")
                + ",\"outreach_opt_out\":\"" + optOut + "\""
                + ",\"enrollment_status\":\"active\"}";
    }

    private void writeFeed(
            String snapshot,
            String memberData,
            String claimData) throws Exception {

        for (int page = 1; page <= 5; page++) {
            String data = page == 1 ? memberData : "[]";

            Files.writeString(
                    dataDir.resolve("members_page_" + page + ".json"),
                    "{\"snapshot_date\":\"" + snapshot
                            + "\",\"data\":" + data + "}");
        }

        Files.writeString(
                dataDir.resolve("recent_claims.json"),
                "{\"data\":" + claimData + "}");
    }
}
