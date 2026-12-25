package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.MonthlyClosingStore;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupShareable;
import com.kista.api.finance.domain.model.MonthlyClosing;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

// 재무 쓰기(등록/수정/삭제/공유) 전에 대상 날짜가 속한 달이 기록 점검 완료 상태인지 검사하는 공용 가드.
// final 아님 — 서비스 단위테스트에서 mock 대상.
@Component
@RequiredArgsConstructor
class MonthlyClosingGuard {

    private final MonthlyClosingStore monthlyClosingStore;
    private final FinanceGroupStore financeGroupStore; // 개인 기록 소유자가 요청자가 아닐 때 소유자의 현재 그룹 조회

    // date가 속한 달(yyyy-MM)이 record가 속한 장부에서 마감됐으면 MonthClosedException.
    // 보는 사람의 범위가 아니라 기록의 장부로 판정한다 — 그룹 기록은 그 그룹의 마감 행, 개인 기록은 소유자의 개인
    // 마감 행 또는 소유자가 지금 속한 그룹의 마감 행(둘 중 하나라도 완료면 마감). 그래서 개인 마감 뒤 그룹에 들어가도
    // 개인 마감이 풀리지 않고, 그룹을 떠난 사람도 그 그룹 마감을 피하지 못한다. 신규 등록·공유 전환·해제는
    // 들어갈 장부로 만든 기록을 넘긴다. requester는 소유자가 요청자 본인일 때 현재 그룹 조회를 아끼는 데만 쓴다.
    void verifyMonthOpen(FinanceScope requester, GroupShareable<?> record, LocalDate date) {
        String month = YearMonth.from(date).toString(); // "2026-09" — DB month 컬럼 포맷과 일치
        boolean closed = record.groupId() != null
                ? monthlyClosingStore.isMonthClosed(record.groupId(), null, month)
                : monthlyClosingStore.isMonthClosed(currentGroupOf(record.userId(), requester), record.userId(), month);
        if (closed) {
            throw new MonthlyClosing.MonthClosedException(month);
        }
    }

    private UUID currentGroupOf(UUID ownerId, FinanceScope requester) {
        return ownerId.equals(requester.userId()) ? requester.groupId() : financeGroupStore.findCurrentGroupId(ownerId).orElse(null);
    }
}
