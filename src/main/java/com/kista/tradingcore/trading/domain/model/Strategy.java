package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;

import java.util.Comparator;
import java.util.UUID;

// 계좌별 영속 전략 설정 — 여러 StrategyCycle(매매 라운드)을 거느림
public record Strategy(
        UUID id,                    // PK
        UUID accountId,             // FK → accounts.id
        StrategyType type,                  // 매매 전략 종류
        StrategyStatus status,              // 전략 실행 상태
        StrategyTicker ticker,              // 거래 종목 (매매 도메인 메타: 익절률 + 설명)
        CycleRestartPolicy cycleRestart     // 사이클 종료 후 재시작 정책(자동 시작 여부 + 재투자 비율)
) {
    // 계좌 안 전략 표시 순서 — 유형(enum 선언순) → 종목명 → 등록순(시간순 UUID v7 id)
    public static final Comparator<Strategy> DISPLAY_ORDER = Comparator
            .comparing(Strategy::type)
            .thenComparing(s -> s.ticker().name())
            .thenComparing(Strategy::id, Comparator.nullsLast(Comparator.naturalOrder()));

    // 같은 계좌 안 접수 순서 — 유형(enum 선언순: P → 무한매수법 → VR → DCA) → 등록순(시간순 UUID v7 id)
    // 예수금·수량이 모자라면 앞선 전략이 먼저 접수돼 남은 몫을 쓴다
    public static final Comparator<Strategy> PLACEMENT_ORDER = Comparator
            .comparing(Strategy::type)
            .thenComparing(Strategy::id, Comparator.nullsLast(Comparator.naturalOrder()));

    // 상태만 교체 — 나머지 필드 보존
    public Strategy withStatus(StrategyStatus newStatus) {
        return new Strategy(id, accountId, type, newStatus, ticker, cycleRestart);
    }

    // 재시작 정책만 교체
    public Strategy withCycleRestart(CycleRestartPolicy newCycleRestart) {
        return new Strategy(id, accountId, type, status, ticker, newCycleRestart);
    }

    public boolean isInfinite() {
        return type == StrategyType.INFINITE;
    }

    public boolean isPrivacy() {
        return type == StrategyType.PRIVACY;
    }

    // 기준 매매표(PRIVACY)가 필요한 전략인지 — 타입 술어가 아니라 capability가 SSOT
    public boolean requiresPrivacyBase() {
        return type.capability().requiresPrivacyBase();
    }

    // 사이클 재시작 정책(자동 시작·재투자 비율) 선택 가능 여부 — capability가 SSOT
    public boolean supportsCycleSeed() {
        return type.capability().supportsCycleSeed();
    }

    public boolean isDca() {
        return type == StrategyType.DCA;
    }

    public boolean isVr() {
        return type == StrategyType.VR;
    }

    public boolean isActive() {
        return status == StrategyStatus.ACTIVE;
    }

    public boolean isPaused() {
        return status == StrategyStatus.PAUSED;
    }

    public boolean isArchived() {
        return status == StrategyStatus.ARCHIVED;
    }

    // 보관된 전략은 변경 불가 — 수정 경로 진입 시 호출
    public void requireNotArchived() {
        if (isArchived()) throw new IllegalStateException("종료된 전략은 변경할 수 없습니다.");
    }
}
