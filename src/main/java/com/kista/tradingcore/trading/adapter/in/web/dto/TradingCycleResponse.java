package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.calendar.domain.model.DstInfo;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyAction;
import com.kista.tradingcore.trading.domain.model.StrategyActionJudgment;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZonedDateTime;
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
        @Schema(description = "등록 응답 전용 — 오늘 시작인데 오늘 개장 배치 이후 등록돼 오늘 밤 장 시작 주문(INFINITE 지정가 매도·VR 사다리)이 자동 생성되지 않으면 true(PRIVACY는 항상 false, 미국 휴장일엔 거짓 양성 가능). 등록 외 응답에선 생략")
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

    // VR 전략 응답 요약 DTO
    public record VrSummary(
            @Schema(description = "V값 (실력 기준선)")
            BigDecimal value,
            @Schema(description = "밴드 폭 (%)", example = "15.00")
            BigDecimal bandWidth,
            @Schema(description = "리밸런싱 주기 (주 단위)", example = "4")
            int intervalWeeks,
            @Schema(description = "주기당 추가 예수금 (USD, 음수=인출)", example = "0")
            int recurringAmount,
            @Schema(description = "pool 상한 금액 (USD)")
            BigDecimal poolLimit,
            @Schema(description = "현재 pool(예수금, USD) — 최신 포지션 기준, 개장값(initialDeposit)과 다름")
            @Nullable BigDecimal currentPool,
            @Schema(description = "pool 상한 비율(0~1) — 현재 사이클 고정 스냅샷", example = "0.75")
            BigDecimal poolLimitRate,
            @Schema(description = "실력공식 경사 계수 (G) — 현재 사이클 고정 스냅샷", example = "10")
            int gradient,
            @Schema(description = "램프 시작 시점(경과 0주) gradient(G) 값", example = "10")
            int initialGradient,
            @Schema(description = "gradient 램프 시작 전 유예 주수", example = "52")
            int gGraceWeeks,
            @Schema(description = "gradient가 한 단계 상승하는 주기 (주 단위)", example = "26")
            int gStepWeeks,
            @Schema(description = "gradient 램프 상한값", example = "20")
            int gMax,
            @Schema(description = "램프 시작 시점(경과 0주) poolLimitRate 값", example = "0.75")
            BigDecimal initialPoolLimitRate,
            @Schema(description = "poolLimitRate 램프 시작 전 유예 주수", example = "52")
            int pGraceWeeks,
            @Schema(description = "poolLimitRate가 한 단계 하강하는 주기 (주 단위)", example = "26")
            int pStepWeeks,
            @Schema(description = "poolLimitRate 램프 하한값", example = "0.50")
            BigDecimal poolLimitFloor,
            @Schema(description = "다음 리밸런싱(롤오버) 예정일 = 사이클 시작일 + 주기, 그날이 비거래일(KST 일·월, 미국 휴장)이면 그 직전 거래일. 장기 정지 등으로 여러 번 지났으면 가장 최근에 지난 롤오버일이고, 재개하면 그 날짜로 한 번에 교체된다(적립·인출 1회). 이 날 마감 리포트에서 이 날 종가로 평가해 교체된다. 종가가 없으면 다음 매매일에 재시도하므로 교체 전까지 지난 날짜일 수 있다. 종료된 전략·종료 사이클이면 null", example = "2026-12-24")
            @Nullable LocalDate nextRolloverDate,
            @Schema(description = "다음 롤오버(nextRolloverDate) 시점에 적용될 gradient — 램프 재계산 예정값(현재 사이클에 저장된 램프 주수 + nextRolloverDate까지 지난 주기 기준, 휴장으로 앞당겨도 같다). nextRolloverDate가 null이면 null", example = "12")
            @Nullable Integer nextGradient,
            @Schema(description = "다음 롤오버(nextRolloverDate) 시점에 적용될 pool 상한 비율(0~1) — 램프 재계산 예정값(현재 사이클에 저장된 램프 주수 + nextRolloverDate까지 지난 주기 기준, 휴장으로 앞당겨도 같다). nextRolloverDate가 null이면 null", example = "0.65")
            @Nullable BigDecimal nextPoolLimitRate
    ) {
        // trading 소유 VrSummary(com.kista.tradingcore.trading.domain.model.VrSummary) → 응답 DTO 변환
        static VrSummary from(com.kista.tradingcore.trading.domain.model.VrSummary s) {
            return new VrSummary(s.value(), s.bandWidth(), s.intervalWeeks(),
                    s.recurringAmount(), s.poolLimit(), s.currentPool(), s.poolLimitRate(), s.gradient(),
                    s.initialGradient(), s.gGraceWeeks(), s.gStepWeeks(), s.gMax(),
                    s.initialPoolLimitRate(), s.pGraceWeeks(), s.pStepWeeks(), s.poolLimitFloor(), s.nextRolloverDate(),
                    s.nextGradient(), s.nextPoolLimitRate());
        }
    }

    public static TradingCycleResponse from(StrategyDetail detail) {
        return of(detail, null);
    }

    private static TradingCycleResponse of(StrategyDetail detail, Boolean todayOpenBatchMissed) {
        Strategy c = detail.strategy();
        StrategyActionJudgment actions = StrategyActionJudgment.of(detail); // 이미 조립된 상세만으로 판정 — 추가 조회 없음
        return new TradingCycleResponse(
                c.id(), c.accountId(),
                c.type().name(), c.status().name(),
                c.ticker().name(), detail.initialDeposit(),
                detail.startDate(),
                c.cycleRestart().autoStart(),
                c.cycleRestart().reinvestPercent(),
                detail.divisionCount(),
                detail.isReverseMode(),
                detail.currentRound(),
                detail.currentHoldings(),
                detail.avgPrice(),
                detail.vr() != null ? VrSummary.from(detail.vr()) : null,
                detail.dca() != null ? DcaResponse.from(detail.dca()) : null,
                detail.cycleInProgress(),
                detail.ledgerDeposit(),
                todayOpenBatchMissed,
                actions.allowed(),
                actions.blocked().stream().map(b -> new BlockedAction(b.action(), b.reason())).toList()
        );
    }

    // 등록 응답 — 오늘 개장 배치 이후 등록 여부를 함께 싣는다(판정 SSOT는 DstInfo). 동작은 바꾸지 않고 안내만 —
    // 그날 AT_OPEN 주문은 이번 개장 배치가 이미 지나 자동 접수되지 않는다
    public static TradingCycleResponse forRegistration(StrategyDetail detail, ZonedDateTime nowKst) {
        return of(detail,
                !detail.strategy().isPrivacy() && !detail.strategy().isDca() && DstInfo.openBatchMissedAt(detail.startDate(), nowKst)); // PRIVACY는 AT_OPEN 주문이 없고 DCA는 자체 판정 기준이 있어 해당 없음
    }
}
