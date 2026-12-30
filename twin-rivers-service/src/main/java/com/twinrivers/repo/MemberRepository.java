package com.twinrivers.repo;

import com.twinrivers.domain.Member;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MemberRepository extends JpaRepository<Member, Long> {
    Optional<Member> findByTenantIdAndMemberKey(String tenantId, String memberKey);

    Page<Member> findByTenantId(String tenantId, Pageable pageable);

    Page<Member> findByTenantIdAndCareManagerIgnoreCase(
            String tenantId, String careManager, Pageable pageable
    );

    Page<Member> findByTenantIdAndRiskTier(
            String tenantId, Integer riskTier, Pageable pageable
    );

    Page<Member> findByTenantIdAndCareManagerIgnoreCaseAndRiskTier(
            String tenantId, String careManager, Integer riskTier, Pageable pageable
    );

    List<Member> findByTenantIdAndCareManagerIgnoreCase(
            String tenantId, String careManager
    );

    long countByTenantId(String tenantId);

    Optional<Member> findByTenantIdAndMemberKeyIgnoreCase(
            String tenantId, String memberKey);
}
