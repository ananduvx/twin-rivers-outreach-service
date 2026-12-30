package com.twinrivers.api;

import com.twinrivers.domain.IngestRun;
import com.twinrivers.repo.ClaimRepository;
import com.twinrivers.repo.IngestRunRepository;
import com.twinrivers.repo.MemberRepository;
import com.twinrivers.repo.OutcomeRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class AdminController {
    private final MemberRepository members;
    private final ClaimRepository claims;
    private final OutcomeRepository outcomes;
    private final IngestRunRepository runs;
    private final JdbcTemplate jdbc;

    @Value("${app.tenant-id}")
    private String tenant;

    public AdminController(
            MemberRepository members,
            ClaimRepository claims,
            OutcomeRepository outcomes,
            IngestRunRepository runs,
            JdbcTemplate jdbc
    ) {
        this.members = members;
        this.claims = claims;
        this.outcomes = outcomes;
        this.runs = runs;
        this.jdbc = jdbc;
    }

    @GetMapping("/ready")
    public Map<String, Object> ready() {
        jdbc.queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "ready", "database", "available");
    }

    @GetMapping("/admin/status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tenant", tenant);
        result.put("members", members.countByTenantId(tenant));
        result.put("claims", claims.countByTenantId(tenant));
        result.put("outcomes", outcomes.countByTenantId(tenant));
        result.put("checkedAt", Instant.now().toString());

        IngestRun lastRun = runs
                .findFirstByTenantIdAndStatusOrderByCompletedAtDesc(tenant, "SUCCESS")
                .orElse(null);

        result.put("lastIngestAt",
                lastRun == null || lastRun.completedAt == null
                        ? null : lastRun.completedAt.toString());
        result.put("lastIngestStatus",
                lastRun == null ? "NEVER_RUN" : lastRun.status);

        return result;
    }
}
