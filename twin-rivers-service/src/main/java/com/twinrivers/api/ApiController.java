package com.twinrivers.api;

import com.twinrivers.domain.Member;
import com.twinrivers.domain.OutreachOutcome;
import com.twinrivers.repo.MemberRepository;
import com.twinrivers.repo.OutcomeRepository;
import com.twinrivers.service.IngestService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class ApiController {
    private final MemberRepository members;
    private final OutcomeRepository outcomes;
    private final IngestService ingest;

    @Value("${app.tenant-id}")
    private String tenant;

    public ApiController(
            MemberRepository members,
            OutcomeRepository outcomes,
            IngestService ingest
    ) {
        this.members = members;
        this.outcomes = outcomes;
        this.ingest = ingest;
    }

    @GetMapping("/members/{memberKey}")
    public ResponseEntity<?> member(@PathVariable String memberKey) {
        return members.findByTenantIdAndMemberKeyIgnoreCase(tenant, memberKey)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/members")
    public Page<Member> search(
            @RequestParam(required = false) String careManager,
            @RequestParam(required = false) Integer riskTier,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        validatePage(page, size);
        PageRequest pageable = PageRequest.of(
                page, size, Sort.by(Sort.Direction.ASC, "memberKey")
        );

        if (careManager != null && !careManager.isBlank() && riskTier != null) {
            return members.findByTenantIdAndCareManagerIgnoreCaseAndRiskTier(
                    tenant, careManager.trim(), riskTier, pageable
            );
        }
        if (careManager != null && !careManager.isBlank()) {
            return members.findByTenantIdAndCareManagerIgnoreCase(
                    tenant, careManager.trim(), pageable
            );
        }
        if (riskTier != null) {
            return members.findByTenantIdAndRiskTier(tenant, riskTier, pageable);
        }
        return members.findByTenantId(tenant, pageable);
    }

    @GetMapping("/worklists/{careManager}")
    public List<Member> worklist(@PathVariable String careManager) {
        return members.findByTenantIdAndCareManagerIgnoreCase(tenant, careManager)
                .stream()
                .filter(m -> !m.outreachOptOut)
                .filter(m -> !"deceased".equalsIgnoreCase(m.enrollmentStatus))
                .filter(m -> "active".equalsIgnoreCase(m.enrollmentStatus))
                .filter(m -> m.openGaps != null && !m.openGaps.isBlank()
                        && !"[]".equals(m.openGaps))
                // Assumption: larger riskTier number means higher priority.
                .sorted(Comparator
                        .comparing((Member m) -> m.riskTier,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(m -> m.lastContactAt,
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(m -> m.memberKey))
                .toList();
    }

    @PostMapping("/members/{memberKey}/outcomes")
    @Transactional
    public ResponseEntity<?> outcome(
            @PathVariable String memberKey,
            @RequestBody Map<String, String> body
    ) {
        Member member = members.findByTenantIdAndMemberKeyIgnoreCase(tenant, memberKey)
                .orElse(null);

        if (member == null) return ResponseEntity.notFound().build();

        if (member.outreachOptOut
                || !"active".equalsIgnoreCase(member.enrollmentStatus)) {
            return ResponseEntity.status(409)
                    .body(Map.of("error", "member is not eligible for outreach"));
        }

        String value = body.get("outcome");
        if (value == null || value.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "outcome is required"));
        }

        OutreachOutcome saved = new OutreachOutcome();
        saved.tenantId = tenant;
        saved.memberKey = memberKey;
        saved.outcome = value.trim();
        saved.actor = body.getOrDefault("actor", "unknown").trim();
        saved.occurredAt = Instant.now();

        outcomes.save(saved);

        member.lastContactOutcome = saved.outcome;
        member.lastContactAt = saved.occurredAt;
        member.updatedAt = saved.occurredAt;
        members.save(member);

        return ResponseEntity.status(201).body(saved);
    }

    @PostMapping("/admin/ingest")
    public Map<String, Object> ingest() throws Exception {
        return ingest.ingest();
    }

    private void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException(
                    "page must be >= 0 and size must be between 1 and 100"
            );
        }
    }
}
