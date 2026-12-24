package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.MonthlyClosing;
import com.kista.shared.platform.persistence.UuidV7;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class MonthlyClosingStore {

    private final FinanceMonthlyClosingJpaRepository jpaRepository;

    // 내 개인 마감 행 ∪ 현재 그룹 마감 행(scope.groupId()는 무그룹 유저면 null — 개인 행만). 월별 합치기는 서비스가 한다.
    public List<MonthlyClosing> findActiveScope(FinanceScope scope) {
        return jpaRepository.findActiveScope(scope.userId(), scope.groupId()).stream()
                .map(FinanceMonthlyClosingEntity::toDomain)
                .toList();
    }

    // (group_id, month) 유니크 제약 위 upsert — ON CONFLICT로 race 없이 처리
    public MonthlyClosing upsert(UUID groupId, UUID userId, String month, boolean completed) {
        // group_id null 여부에 따라 서로 다른 partial unique index를 대상으로 하는 upsert로 분기한다
        // (finance_monthly_closings는 group_id IS NOT NULL/IS NULL 두 개의 partial unique index를 갖는다).
        // 네이티브 upsert는 엔티티를 반환하지 않으므로 유니크 제약으로 다시 조회한다. 개인 마감은
        // group_id IS NULL만으로 조회하면 유저 무관하게 매칭돼(다른 유저의 같은 달 개인 마감과 충돌)
        // 2건 이상 잡힐 수 있어 반드시 user_id까지 좁힌 전용 조회를 쓴다.
        if (groupId != null) {
            jpaRepository.upsertGroup(UuidV7.next(), groupId, userId, month, completed);
            return jpaRepository.findByGroupIdAndMonth(groupId, month)
                    .map(FinanceMonthlyClosingEntity::toDomain)
                    .orElseThrow(() -> new NoSuchElementException("월 마감 upsert 직후 조회 실패: " + groupId + "/" + month));
        }
        jpaRepository.upsertPersonal(UuidV7.next(), userId, month, completed);
        return jpaRepository.findByUserIdAndGroupIdIsNullAndMonth(userId, month)
                .map(FinanceMonthlyClosingEntity::toDomain)
                .orElseThrow(() -> new NoSuchElementException("월 마감 upsert 직후 조회 실패: " + userId + "/" + month));
    }

    // groupId의 그룹 마감 행 또는 userId의 개인 마감 행 중 하나라도 completed면 true(합집합). null인 축은 보지 않고,
    // 행이 없으면 false. 어느 축을 넘길지는 MonthlyClosingGuard가 기록의 장부로 정한다.
    public boolean isMonthClosed(UUID groupId, UUID userId, String month) {
        // 그룹 마감 행 또는 개인 마감 행 — 합집합(null인 축은 보지 않는다)
        boolean groupClosed = groupId != null && jpaRepository.findByGroupIdAndMonth(groupId, month)
                .map(FinanceMonthlyClosingEntity::toDomain).map(MonthlyClosing::completed).orElse(false);
        return groupClosed || userId != null && jpaRepository.findByUserIdAndGroupIdIsNullAndMonth(userId, month)
                .map(FinanceMonthlyClosingEntity::toDomain).map(MonthlyClosing::completed).orElse(false);
    }

    // 탈퇴 30일 뒤 — 개인 마감 행만(그룹 마감은 남은 그룹원의 장부다)
    public void deletePersonalByUserId(UUID userId) {
        jpaRepository.deletePersonalByUserId(userId);
    }
}
