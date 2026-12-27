package com.kista.api.ops.adapter.in.web.dto;

import com.kista.api.ops.domain.model.SplitLedgerValues;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 관리자 전략별 주식분할 반영 상태 응답 DTO
public record AdminSplitApplicationResponse(
        @Schema(description = "전략 ID")
        UUID strategyId,
        @Schema(description = "계좌 ID")
        UUID accountId,
        @Schema(description = "계좌 별칭")
        String accountNickname,
        @Schema(description = "소유자 닉네임 (사용자를 찾지 못하면 null)")
        @Nullable String ownerNickname,
        @Schema(description = "증권사 코드", example = "TOSS")
        String broker,
        @Schema(description = "전략 종류", example = "INFINITE")
        String strategyType,
        @Schema(description = "반영 상태 (라벨은 메타 splitApplicationStatuses)")
        SplitApplicationStatus status,
        @Schema(description = "반영 전 값 — PENDING이면 지금 원장, APPLIED면 반영 직전 값")
        SplitLedgerValues before,
        @Schema(description = "분할 비율로 계산한 값. 계산할 수 없거나 APPLIED면 null")
        @Nullable SplitComputedValues computed,
        @Schema(description = "실제 반영한 값 (PENDING이면 null)")
        @Nullable SplitLedgerValues applied,
        @Schema(description = "증권사 보유 수량. 조회(GET)에서만 채운다. null이면 MOCK은 비교 대상 없음, 그 외는 조회 실패")
        @Nullable BigDecimal brokerQuantity,
        @Schema(description = "반영할 수 없는 이유 — 있으면 사유를 적어도 반영할 수 없다")
        @Nullable String blockedReason,
        @Schema(description = "사유를 적어야 반영할 수 있는 이유 — 있으면 계산값과 같아도 reason이 필수다")
        @Nullable String reasonRequiredMessage,
        @Schema(description = "반영하면 마감 리포트 없이 닫을 거래일. 반영(POST) 응답이면 이번에 닫은 거래일. 없으면 빈 배열")
        List<LocalDate> closedTradeDates,
        @Schema(description = "기록한 끝수 대금 (USD, 기록 전이면 null)")
        @Nullable BigDecimal cashInLieu,
        @Schema(description = "반영 시각 (PENDING이면 null)")
        @Nullable Instant appliedAt
) {
    public static AdminSplitApplicationResponse from(SplitApplicationView view, Map<UUID, UserSummary> userMap) {
        UserSummary owner = userMap.get(view.account().userId());
        return new AdminSplitApplicationResponse(
                view.strategy().id(), view.account().id(), view.account().nickname(), owner == null ? null : owner.nickname(),
                view.account().broker().name(), view.strategy().type().name(), view.application().status(),
                SplitLedgerValues.from(view.before()),
                view.computed() == null ? null : SplitComputedValues.from(view.computed()),
                view.applied() == null ? null : SplitLedgerValues.from(view.applied()),
                view.brokerQuantity(), view.blockedReason(), view.reasonRequiredMessage(), view.closedTradeDates(),
                view.application().cashInLieu(), view.application().appliedAt());
    }
}
