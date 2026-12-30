package com.twinrivers.api;

import com.twinrivers.domain.Member;
import com.twinrivers.domain.OutreachOutcome;
import com.twinrivers.repo.MemberRepository;
import com.twinrivers.repo.OutcomeRepository;
import com.twinrivers.service.IngestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ApiControllerTest {
    private MemberRepository members;
    private OutcomeRepository outcomes;
    private ApiController controller;

    @BeforeEach
    void setUp() throws Exception {
        members = mock(MemberRepository.class);
        outcomes = mock(OutcomeRepository.class);
        controller = new ApiController(members, outcomes, mock(IngestService.class));
        var tenant = ApiController.class.getDeclaredField("tenant");
        tenant.setAccessible(true);
        tenant.set(controller, "tenant-a");
    }

    @Test
    void lookupReturns404ForUnknownMember() {
        when(members.findByTenantIdAndMemberKeyIgnoreCase("tenant-a", "missing")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, controller.member("missing").getStatusCode());
    }

    @Test
    void lookupReturnsMemberWhenFound() {
        Member member = activeMember("SYN-1");
        when(members.findByTenantIdAndMemberKeyIgnoreCase("tenant-a", "SYN-1")).thenReturn(Optional.of(member));
        ResponseEntity<?> response = controller.member("SYN-1");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertSame(member, response.getBody());
    }

    @Test
    void worklistExcludesOptedOutAndNonActiveMembers() {
        Member eligible = activeMember("A");
        Member optedOut = activeMember("B");
        optedOut.outreachOptOut = true;
        Member pending = activeMember("C");
        pending.enrollmentStatus = "pending";
        when(members.findByTenantIdAndCareManagerIgnoreCase("tenant-a", "Chandra P."))
                .thenReturn(List.of(eligible, optedOut, pending));

        List<Member> result = controller.worklist("Chandra P.");

        assertEquals(List.of("A"), result.stream().map(m -> m.memberKey).toList());
    }

    @Test
    void worklistSortsHigherRiskFirst() {
        Member low = activeMember("LOW");
        low.riskTier = 1;
        Member high = activeMember("HIGH");
        high.riskTier = 3;
        when(members.findByTenantIdAndCareManagerIgnoreCase("tenant-a", "Chandra P."))
                .thenReturn(List.of(low, high));

        assertEquals(List.of("HIGH", "LOW"), controller.worklist("Chandra P.")
                .stream().map(m -> m.memberKey).toList());
    }

    @Test
    void outcomeReturns404WhenMemberDoesNotExist() {
        when(members.findByTenantIdAndMemberKeyIgnoreCase("tenant-a", "missing")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND,
                controller.outcome("missing", Map.of("outcome", "reached")).getStatusCode());
    }

    @Test
    void outcomeRejectsOptedOutMember() {
        Member member = activeMember("SYN-1");
        member.outreachOptOut = true;
        when(members.findByTenantIdAndMemberKeyIgnoreCase("tenant-a", "SYN-1")).thenReturn(Optional.of(member));
        assertEquals(HttpStatus.CONFLICT,
                controller.outcome("SYN-1", Map.of("outcome", "reached")).getStatusCode());
        verifyNoInteractions(outcomes);
    }

    @Test
    void outcomeRequiresNonBlankValue() {
        when(members.findByTenantIdAndMemberKeyIgnoreCase("tenant-a", "SYN-1"))
                .thenReturn(Optional.of(activeMember("SYN-1")));
        assertEquals(HttpStatus.BAD_REQUEST,
                controller.outcome("SYN-1", Map.of("outcome", " ")).getStatusCode());
        verifyNoInteractions(outcomes);
    }

    @Test
    void validOutcomeIsPersistedAndUpdatesMemberContact() {
        Member member = activeMember("SYN-1");
        when(members.findByTenantIdAndMemberKeyIgnoreCase("tenant-a", "SYN-1")).thenReturn(Optional.of(member));
        when(outcomes.save(any(OutreachOutcome.class))).thenAnswer(i -> i.getArgument(0));

        ResponseEntity<?> response = controller.outcome("SYN-1", Map.of("outcome", " reached ", "actor", "agent-1"));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals("reached", member.lastContactOutcome);
        assertNotNull(member.lastContactAt);
        verify(outcomes).save(argThat(o -> o.outcome.equals("reached") && o.tenantId.equals("tenant-a")));
        verify(members).save(member);
    }

    private Member activeMember(String key) {
        Member m = new Member();
        m.tenantId = "tenant-a";
        m.memberKey = key;
        m.careManager = "Chandra P.";
        m.riskTier = 2;
        m.openGaps = "[\"CBP\"]";
        m.enrollmentStatus = "active";
        return m;
    }
}
