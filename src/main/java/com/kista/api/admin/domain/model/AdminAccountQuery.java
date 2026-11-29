package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.InstantKeyset;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 관리자 계좌 목록 조회 조건 — 정렬은 created_at DESC, id DESC. 필터는 null이면 미적용
public record AdminAccountQuery(
        @Nullable UUID userId,               // 소유자
        @Nullable Broker broker,             // 증권사
        @Nullable StrategyType strategyType, // 해당 종류의 전략(삭제 안 됨, 상태 무관)을 가진 계좌
        @Nullable LocalDate from,            // 생성일(KST) 하한(포함)
        @Nullable LocalDate to,              // 생성일(KST) 상한(포함)
        @Nullable InstantKeyset after,       // 커서 행 (첫 페이지는 null)
        @Nullable Integer limit              // null이면 전량
) {
}
