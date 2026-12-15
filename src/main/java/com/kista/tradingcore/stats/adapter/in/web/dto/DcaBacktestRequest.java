package com.kista.tradingcore.stats.adapter.in.web.dto;

import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.stats.domain.backtest.DcaBacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.DcaCashFlowMode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

// DCA 백테스트 요청 본문 — 규칙 모양은 운영 DCA 등록(trading DcaRuleRequest)과 같고 규칙 키만 없다.
// trading 웹 DTO는 그 모듈 내부라 stats가 자기 DTO를 둔다(decisions.md "DCA 백테스트") — 검증은 도메인 생성자(IAE→400)
public record DcaBacktestRequest(
        @NotNull(message = "종목은 필수입니다.") StrategyTicker ticker,   // 거래 종목 (DCA 지원 종목만)
        @NotNull(message = "시작일은 필수입니다.") LocalDate from,         // 시뮬레이션 시작일
        @NotNull(message = "종료일은 필수입니다.") LocalDate to,           // 시뮬레이션 종료일
        @Schema(description = "시작 예수금 (USD, 미입력 0)")
        @Nullable BigDecimal seed,                                        // 시작 예수금
        @Schema(description = "시작 보유 수량 — 기존 보유 포지션부터 시작할 때")
        @Nullable Integer initialHoldings,                                // 시작 보유 수량
        @Schema(description = "시작 평단가 — initialHoldings가 있으면 필수")
        @Nullable BigDecimal initialAvgPrice,                             // 시작 평단가
        @Schema(description = "현금 흐름 방식 — 미입력이면 DEPOSIT_PER_ROUND(매수 회차마다 입금)")
        @Nullable DcaCashFlowMode cashFlowMode,                           // 현금 흐름 방식
        @Schema(description = "DCA 규칙 목록 (1~10개, 입력 순서 = 결과의 규칙 순번)")
        @Nullable List<@Valid @Nullable Rule> rules                       // 규칙 목록
) {

    @Schema(name = "DcaBacktestRule")
    public record Rule(
            @NotNull(message = "매매 방향은 필수입니다.") OrderDirection direction,     // 매수/매도
            @NotNull(message = "주기는 필수입니다.") DcaFrequency frequency,           // 주기
            @Nullable DayOfWeek dayOfWeek,                                            // WEEKLY 전용
            @Nullable Integer dayOfMonth,                                             // MONTHLY 전용, null=말일
            @NotNull(message = "주문 유형은 필수입니다.") OrderType orderType,          // MOO | MOC
            @NotNull(message = "규모는 필수입니다.") @Valid Sizing sizing,              // 규모
            @NotNull(message = "가용 부족 정책은 필수입니다.") DcaShortfallPolicy shortfall, // 가용 부족 정책
            @Nullable List<@Nullable Condition> conditions                            // 추가 조건(AND) — null이면 빈 목록
    ) {
        // ruleKey: 입력 순서로 붙인 "rule-N" — 주문 leg·규칙별 집계 키
        DcaRule toDomain(String ruleKey) {
            if (conditions != null && conditions.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("조건 항목이 비어 있습니다.");
            }
            // 조건 null은 DcaRule이 빈 조건 목록으로 정규화
            List<DcaCondition> domainConditions = conditions == null ? null : conditions.stream().map(Condition::toDomain).toList();
            return new DcaRule(ruleKey, direction, frequency, dayOfWeek, dayOfMonth, orderType,
                    sizing.toDomain(), shortfall, domainConditions);
        }
    }

    @Schema(name = "DcaBacktestSizing")
    public record Sizing(
            @NotNull(message = "규모 방식은 필수입니다.") DcaSizingType type, // AMOUNT | HOLDING_PERCENT(SELL 전용)
            @Schema(description = "AMOUNT 전용 회차 금액 (USD)")
            @Nullable BigDecimal amount,                                     // AMOUNT 전용
            @Schema(description = "HOLDING_PERCENT 전용 보유 비율 (0 초과 100 이하)")
            @Nullable BigDecimal percent                                     // HOLDING_PERCENT 전용
    ) {
        DcaSizing toDomain() {
            return new DcaSizing(type, amount, percent);
        }
    }

    @Schema(name = "DcaBacktestCondition")
    public record Condition(
            @Nullable DcaIndicator indicator, // 지표
            @Nullable DcaOperator operator,   // 비교 연산자
            @Nullable Integer smaPeriod,      // SMA 전용
            @Nullable BigDecimal threshold    // SMA 외 기준값
    ) {
        DcaCondition toDomain() {
            return new DcaCondition(indicator, operator, smaPeriod, threshold);
        }
    }

    public DcaBacktestCommand toCommand() {
        // @NotNull 대신 여기서 확인 — detail에 문구를 그대로 싣는 400 (운영 등록과 같은 문구)
        if (rules == null) throw new IllegalArgumentException("DCA 규칙은 필수입니다.");
        if (rules.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException("규칙 항목이 비어 있습니다.");
        // 요청엔 키가 없다 — 입력 순서로 "rule-N"을 붙인다(결과 규칙 순번과 같다)
        DcaStrategyConfig config = new DcaStrategyConfig(IntStream.range(0, rules.size())
                .mapToObj(i -> rules.get(i).toDomain("rule-" + (i + 1))).toList());
        return new DcaBacktestCommand(ticker, from, to, seed, initialHoldings, initialAvgPrice, cashFlowMode, config);
    }
}
