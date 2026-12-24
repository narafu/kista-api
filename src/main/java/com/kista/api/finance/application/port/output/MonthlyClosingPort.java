package com.kista.api.finance.application.port.output;

import com.kista.api.finance.domain.model.MonthlyClosing;
import com.kista.api.finance.domain.model.FinanceScope;

import java.util.List;
import java.util.UUID;

public interface MonthlyClosingPort {
    // 내 개인 마감 행 ∪ 현재 그룹 마감 행(scope.groupId()는 무그룹 유저면 null — 개인 행만). 월별 합치기는 서비스가 한다.
    List<MonthlyClosing> findActiveScope(FinanceScope scope);

    // (group_id, month) 유니크 제약 위 upsert — 어댑터가 ON CONFLICT로 race 없이 처리
    MonthlyClosing upsert(UUID groupId, UUID userId, String month, boolean completed);

    // groupId의 그룹 마감 행 또는 userId의 개인 마감 행 중 하나라도 completed면 true(합집합). null인 축은 보지 않고,
    // 행이 없으면 false. 어느 축을 넘길지는 MonthlyClosingGuard가 기록의 장부로 정한다.
    boolean isMonthClosed(UUID groupId, UUID userId, String month);

    void deletePersonalByUserId(UUID userId); // 탈퇴 30일 뒤 — 개인 마감 행만(그룹 마감은 남은 그룹원의 장부다)
}
