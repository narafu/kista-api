package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kista.tradingcore.trading.domain.model.KindDetail;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyAction;
import com.kista.tradingcore.trading.domain.model.StrategyActionJudgment;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import com.kista.tradingcore.trading.domain.model.VrSummary;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record TradingCycleResponse(
        @Schema(description = "거래 사이클 고유 ID")
        UUID id,
        @Schema(description = "소속 계좌 ID")
        UUID accountId,
        @Schema(description = "전략 종류", example = "INFINITE")
        String type,
        @Schema(description = "사이클 상태", example = "ACTIVE")
        String status,
        @Schema(description = "거래 종목", example = "TQQQ")
        String ticker,
        @Schema(description = "초기 입금액", example = "2000.00")
        @Nullable BigDecimal initialDeposit,
        @Schema(description = "사이클 시작일 (미래면 시작예정일 — 시작예정일 밤 미국장부터 매매 시작)", example = "2026-08-01")
        @Nullable LocalDate startDate,
        @Schema(description = "사이클 종료 후 새 사이클 자동 시작 여부", example = "true")
        boolean cycleAutoStart,
        @Schema(description = "새 사이클에 넣는 직전 사이클 수익 비율(%) 0~100", example = "100")
        int cycleReinvestPercent,
        @Schema(description = "분할 수 (INFINITE 전략만 non-null)", example = "20")
        @Nullable Integer divisionCount,
        @Schema(description = "리버스모드 활성 여부 (소진 후 모드)", example = "false")
        boolean isReverseMode,
        @Schema(description = "현재 회차 (INFINITE 전략만, 이력 없으면 null)", example = "3.5")
        @Nullable Double currentRound,
        @Schema(description = "최신 포지션 보유 수량", example = "0")
        @Nullable Integer currentHoldings,
        @Schema(description = "최신 포지션 장부 평단가 (USD, 포지션 없거나 보유 0이면 null) — currentHoldings와 같은 포지션 기준, 전 유형 공통", example = "25.1234")
        @Nullable BigDecimal avgPrice,
        @Schema(description = "VR 전략 상세 (VR 전략만 non-null)")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Nullable VrSummary vr,
        @Schema(description = "DCA 전략 상세 (DCA 전략만 non-null)")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Nullable DcaResponse dca,
        @Schema(description = "진행 중인 사이클 존재 여부 — false면 사이클 없음 또는 최신 사이클 종료(투자금 추가 불가, NO_ACTIVE_CYCLE과 동일 기준)", example = "true")
        boolean cycleInProgress,
        @Schema(description = "최신 포지션 장부 예수금 (계좌 통화 USD, 포지션 없으면 null) — 투자금 인출 최대 기준(체결 전·장중 취소된 매수 주문 금액은 인출 시 추가로 제외)", example = "1500.00")
        @Nullable BigDecimal ledgerDeposit,
        @Schema(description = "등록 응답 전용 — 오늘 시작인데 오늘 개장 배치 이후 등록돼 오늘 밤 장 시작 주문(INFINITE 지정가 매도·VR 사다리)이 자동 생성되지 않으면 true(PRIVACY·DCA, 그날 밤이 휴장이거나 시장 일정을 읽지 못하면 false). 등록 외 응답에선 생략")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Nullable Boolean todayOpenBatchMissed,
        @Schema(description = "지금 가능한 전략 행위 (enum 선언순). allowedActions ∪ blockedActions[].action = 이 전략 종류가 지원하는 행위 전체 — 둘 다에 없으면 미지원. 마감 리포트 창·종료 전 당일 주문 마감 반영·재개 시 원장 부족은 판정하지 않아 요청 시 거절될 수 있다")
        List<StrategyAction> allowedActions,
        @Schema(description = "지원하지만 지금 막힌 전략 행위와 사유 (사유 문구는 메타 strategyActionBlockReasons)")
        List<BlockedAction> blockedActions
) {
    // 막힌 행위 하나 — 사유 코드는 항상 있다
    public record BlockedAction(
            @Schema(description = "막힌 행위", example = "ARCHIVE")
            StrategyAction action,
            @Schema(description = "막힌 사유", example = "HAS_HOLDINGS")
            StrategyAction.BlockReason reasonCode
    ) {}

    public static TradingCycleResponse from(StrategyDetail detail) {
        Strategy c = detail.strategy();
        // 종류별 상세를 평평한 응답 필드로 편다 — 해당 종류가 아니면 null
        KindDetail.Infinite infinite = detail.kind() instanceof KindDetail.Infinite i ? i : null;
        KindDetail.Vr vr = detail.kind() instanceof KindDetail.Vr v ? v : null;
        KindDetail.Dca dca = detail.kind() instanceof KindDetail.Dca d ? d : null;
        StrategyActionJudgment actions = StrategyActionJudgment.of(detail); // 이미 조립된 상세만으로 판정 — 추가 조회 없음
        return new TradingCycleResponse(
                c.id(), c.accountId(),
                c.type().name(), c.status().name(),
                c.ticker().name(), detail.initialDeposit(),
                detail.startDate(),
                c.cycleRestart().autoStart(),
                c.cycleRestart().reinvestPercent(),
                infinite != null ? infinite.divisionCount() : null,
                infinite != null && infinite.isReverseMode(),
                infinite != null ? infinite.currentRound() : null,
                detail.currentHoldings(),
                detail.avgPrice(),
                vr != null ? vr.summary() : null,
                dca != null ? DcaResponse.from(dca.summary()) : null,
                detail.cycleInProgress(),
                detail.ledgerDeposit(),
                detail.todayOpenBatchMissed(),
                actions.allowed(),
                actions.blocked().stream().map(b -> new BlockedAction(b.action(), b.reason())).toList()
        );
    }
}
