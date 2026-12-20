package com.kista.tradingcore.trading.domain.model;


import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// 전략 안의 매매 한 라운드 — 매수 시작에서 holdings=0 청산까지
// 여러 StrategyCycle이 동일 Strategy에 누적됨 (사이클 이력 추적 가능)
// 리버스모드 여부는 공통 strategy_cycle이 아닌 INFINITE 상세 모델이 SSOT
public record StrategyCycle(
        UUID id,                          // PK (null이면 @UuidGenerator)
        UUID strategyId,                  // FK → strategy.id
        UUID strategyVersionId,           // FK → strategy_version.id
        BigDecimal startAmount,           // 사이클 개장 총자산 (USD) — 매매 계약(PRIVACY 중간 시작은 FIDA 배수 환산값)
        BigDecimal openAmount,            // 사이클 개장 시가 평가금 (USD) — 통계 원금·실현 기준, 매매 계산에는 쓰지 않는다
        BigDecimal endAmount,             // 사이클 종료 총자산 (USD, 진행 중이면 null)
        LocalDate startDate,              // 사이클 시작일자 (KST)
        LocalDate endDate,                // 사이클 종료일자 (KST, 진행 중이면 null)
        Instant createdAt                 // 생성 시각 (null이면 DB DEFAULT)
) {
    // 개장 평가 = 시작 금액인 사이클(PRIVACY 중간 시작 외 모든 경로) 편의 생성자
    public StrategyCycle(
            UUID id,
            UUID strategyId,
            UUID strategyVersionId,
            BigDecimal startAmount,
            BigDecimal endAmount,
            LocalDate startDate,
            LocalDate endDate,
            Instant createdAt
    ) {
        this(id, strategyId, strategyVersionId, startAmount, startAmount, endAmount, startDate, endDate, createdAt);
    }

    public StrategyCycle(
            UUID id,
            UUID strategyId,
            BigDecimal startAmount,
            BigDecimal endAmount,
            LocalDate startDate,
            LocalDate endDate,
            Instant createdAt
    ) {
        this(id, strategyId, null, startAmount, startAmount, endAmount, startDate, endDate, createdAt);
    }

    // 다음 사이클 시드 — 재투자 비율 정책에 위임(손실은 전부, 수익은 비율만큼). 시작 금액 0이면 원장 전액
    public BigDecimal nextSeed(CycleRestartPolicy policy, BigDecimal ledger) {
        return policy.nextSeed(startAmount, ledger);
    }

    // 거래일 tradeDate 기준 매매 시작 여부 — 시작예정일 당일 거래일은 아직 시작 전(배치·미리보기·VR 재설정 공용)
    public boolean hasStartedBy(LocalDate tradeDate) {
        return tradeDate.isAfter(startDate);
    }

    // 사이클 종료 여부 — 종료일이 기록되면 종료(진행 중이면 null)
    public boolean isEnded() {
        return endDate != null;
    }

    // 종료 기록 완료 — 종료 금액과 종료일이 함께 있다(markEnded가 둘을 한 번에 쓰고 DB CHECK가 고정). 통계의 종료 판정 단일 기준
    public boolean isClosed() {
        return endAmount != null && endDate != null;
    }

    // 시작예정일 지정 — 시작일은 호출부가 주입한다 (오늘 시작이면 Clock 기준 오늘)
    public static StrategyCycle start(UUID strategyId, UUID strategyVersionId, BigDecimal startAmount, BigDecimal openAmount,
                                      LocalDate startDate) {
        return new StrategyCycle(null, strategyId, strategyVersionId,
                startAmount, openAmount, null, startDate, null, null);
    }
}
