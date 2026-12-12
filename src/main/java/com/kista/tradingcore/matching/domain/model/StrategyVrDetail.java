package com.kista.tradingcore.matching.domain.model;

import com.kista.shared.kernel.Currency;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import org.jspecify.annotations.Nullable;
import java.util.UUID;

// VR 전략 버전 상세 — strategy_vr_version 테이블과 매핑
// gradient(G)·poolLimitRate는 전략 최초 시작일부터 경과한 주수에 따라 점진적으로 변하는 "램프" 값이다 (docs/agents/modules/tradingcore/trading-formulas.md "VR 공식" 후속)
public record StrategyVrDetail(
        UUID strategyVersionId,          // FK → strategy_version.id
        int intervalWeeks,               // 리밸런싱 주기 (주 단위, 1 이상)
        BigDecimal bandWidth,            // 매수·매도 사다리 밴드 폭 (% 단위, 예: 15.00)
        int recurringAmount,             // 주기당 추가 예수금 (USD, 음수=인출, 0=없음)
        int initialGradient,             // 램프 시작 시점(경과 0주)의 gradient(G) 값
        int gGraceWeeks,                 // gradient 램프가 시작되기 전 유예 주수 (이 주수 미만이면 initialGradient 유지)
        int gStepWeeks,                  // gradient가 한 단계 상승하는 주기 (주 단위)
        int gMax,                        // gradient 램프의 상한값
        BigDecimal initialPoolLimitRate, // 램프 시작 시점(경과 0주)의 poolLimitRate 값
        int pGraceWeeks,                 // poolLimitRate 램프가 시작되기 전 유예 주수
        int pStepWeeks,                  // poolLimitRate가 한 단계 하강하는 주기 (주 단위)
        BigDecimal poolLimitFloor        // poolLimitRate 램프의 하한값
) {

    // gradient 램프 1단계당 증가폭 — gradientAt 내부 전용(외부 참조 없음, 실측 확인)
    private static final int G_STEP = 1;
    // poolLimitRate 램프 1단계당 감소폭(5%p) — poolLimitRateAt 내부 전용(외부 참조 없음, 실측 확인)
    private static final BigDecimal POOL_LIMIT_STEP = new BigDecimal("0.05");

    // gradientAt: 경과 주수(weeks) 기준 gradient(G) 값 — 유예 주수 이후 gStepWeeks마다 G_STEP씩 상승, gMax에서 상한
    // gStepWeeks<=0은 gradient 램프 비활성화를 의미 — initialGradient에 고정(gMax/gGraceWeeks 무관)
    public int gradientAt(long weeks) {
        if (gStepWeeks <= 0 || weeks < gGraceWeeks) {
            return initialGradient;
        }
        long gSteps = (weeks - gGraceWeeks) / gStepWeeks + 1;
        return (int) Math.min(initialGradient + (long) G_STEP * gSteps, gMax);
    }

    // 사이클 매수 상한(달러) = 개장 예수금 × poolLimitRate (USD 센트 HALF_UP)
    public static BigDecimal poolLimitOf(BigDecimal openingPool, BigDecimal poolLimitRate) {
        return openingPool.multiply(poolLimitRate).setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
    }

    // 다음 롤오버 due일 = 사이클 시작일 + intervalWeeks (당일 포함 도래). 롤오버 판정과 조회 응답이 공용하는 SSOT — 시작일이 없으면 null
    public @Nullable LocalDate nextRolloverDate(@Nullable LocalDate cycleStartDate) {
        return cycleStartDate == null ? null : cycleStartDate.plusWeeks(intervalWeeks);
    }

    // 램프 시계: 전략 최초 사이클 시작일부터 at까지 경과한 완전한 주수(내림) — 운영 중 재설정(오늘 기준)이 쓴다, 시작 전이면 0
    public static long rampWeeks(LocalDate firstCycleStart, LocalDate at) {
        return Math.max(0, ChronoUnit.WEEKS.between(firstCycleStart, at));
    }

    // 롤오버 due일 기준 램프 주수 — 롤오버·다음 롤오버 예정값·백테스트가 공유, 가장 가까운 주로 반올림((일수+3)/7)
    // 비거래 due일을 직전 거래일에 미리 롤오버하면 새 사이클 시작일이 1~3일 당겨져(일·월 시작 → 토, 휴장일 → 전날),
    // 다음 due일이 최초 시작일부터 꽉 찬 주수에 며칠 모자란다(06-01 월 시작, 2주 주기 → 두 번째 due 06-27 = 26일).
    // 내림하면 일정상 4주째 롤오버를 3주로 세 G·pool 상한이 한 사이클 늦게 바뀐다.
    // 한계: 휴장 앞당김이 여러 번 쌓여 4일 이상 벌어지면 다시 한 주 적게 센다
    public static long rampWeeksAtDue(LocalDate firstCycleStart, LocalDate dueDate) {
        long days = ChronoUnit.DAYS.between(firstCycleStart, dueDate);
        return days <= 0 ? 0 : (days + 3) / 7;
    }

    // poolLimitRateAt: 경과 주수(weeks) 기준 poolLimitRate 값 — 유예 주수 이후 pStepWeeks마다 POOL_LIMIT_STEP씩 하강, poolLimitFloor에서 하한
    // pStepWeeks<=0은 poolLimitRate 램프 비활성화를 의미 — initialPoolLimitRate에 고정(poolLimitFloor/pGraceWeeks 무관)
    public BigDecimal poolLimitRateAt(long weeks) {
        if (pStepWeeks <= 0 || weeks < pGraceWeeks) {
            return initialPoolLimitRate.setScale(2, RoundingMode.HALF_UP);
        }
        long pSteps = (weeks - pGraceWeeks) / pStepWeeks + 1;
        BigDecimal decreased = initialPoolLimitRate.subtract(POOL_LIMIT_STEP.multiply(BigDecimal.valueOf(pSteps)));
        return decreased.max(poolLimitFloor).setScale(2, RoundingMode.HALF_UP);
    }
}
