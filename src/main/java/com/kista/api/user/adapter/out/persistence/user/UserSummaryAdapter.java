package com.kista.api.user.adapter.out.persistence.user;

import com.kista.api.user.domain.model.UserSummary;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import jakarta.persistence.EntityManager;
import org.jspecify.annotations.Nullable;
import com.kista.api.user.application.port.output.UserSummaryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.kista.api.user.domain.model.UserStatus;

@Component
@RequiredArgsConstructor
class UserSummaryAdapter implements UserSummaryPort {

    private final UserJpaRepository jpaRepository;
    private final EntityManager entityManager; // 필터·커서 조합 조회용

    @Override
    public List<UserSummary> findAll() {
        return jpaRepository.findAllByOrderByCreatedAtDesc().stream()
                .map(this::toView)
                .toList();
    }

    @Override
    public List<UserSummary> findPage(@Nullable UserStatus status, KstDateRange range, @Nullable InstantKeyset after, int limit) {
        // 동의 전 신규는 가입 신청이 끝나지 않아 목록에서 뺀다. 필터·커서는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩). 소프트 삭제는 엔티티 @SQLRestriction이 건다
        StringBuilder jpql = new StringBuilder("SELECT u FROM UserEntity u WHERE u.signupPendingAt IS NULL");
        if (status != null) jpql.append(" AND u.status = :status");
        if (range.from() != null) jpql.append(" AND u.createdAt >= :from");
        if (range.toExclusive() != null) jpql.append(" AND u.createdAt < :toExclusive");
        if (after != null) jpql.append(" AND (u.createdAt < :afterAt OR (u.createdAt = :afterAt AND u.id < :afterId))");
        jpql.append(" ORDER BY u.createdAt DESC, u.id DESC");
        var query = entityManager.createQuery(jpql.toString(), UserEntity.class).setMaxResults(limit);
        if (status != null) query.setParameter("status", status);
        if (range.from() != null) query.setParameter("from", range.from());
        if (range.toExclusive() != null) query.setParameter("toExclusive", range.toExclusive());
        if (after != null) {
            query.setParameter("afterAt", after.createdAt());
            query.setParameter("afterId", after.id());
        }
        return query.getResultList().stream().map(this::toView).toList();
    }

    @Override
    public Optional<UserSummary> findById(UUID userId) {
        return jpaRepository.findById(userId).map(this::toView);
    }

    // UserEntity에서 직접 읽어 createdAt 손실 없이 UserSummary 생성
    private UserSummary toView(UserEntity e) {
        return new UserSummary(e.getId(), e.getNickname(), e.getStatus(), e.getRole(), e.getCreatedAt());
    }
}
