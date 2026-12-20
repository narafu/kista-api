package com.kista.tradingcore.stats.domain.backtest;

import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

// 시드 전략(VR·INFINITE·PRIVACY) 백테스트의 외부 입력 — 조회는 I/O라 호출측(BacktestService)이 미리 조달한다(DcaMarketInputs와 같은 역할)
public record SeedMarketInputs(
        Map<LocalDate, PrivacyTradeBase> privacyBases, // PRIVACY 기준 매매표(캔들 날짜 키) — 키가 없는 날은 "기준 매매표 미수신"
        List<BigDecimal> closesBeforeStart             // 첫 캔들 이전 확정 종가(오름차순) — INFINITE 별지점 창을 운영처럼 직전 거래일로 채운다
) {
    // 시작 전 종가 개수 — INFINITE 별지점 창 크기(운영 InfiniteKind.STAR_POINT_WINDOW)와 같다
    public static final int CLOSES_BEFORE_START = 5;

    public static final SeedMarketInputs NONE = new SeedMarketInputs(Map.of(), List.of());

    public SeedMarketInputs {
        privacyBases = Map.copyOf(privacyBases);
        closesBeforeStart = List.copyOf(closesBeforeStart);
    }

    public static SeedMarketInputs privacy(Map<LocalDate, PrivacyTradeBase> privacyBases) {
        return new SeedMarketInputs(privacyBases, List.of());
    }

    public static SeedMarketInputs closesBeforeStart(List<BigDecimal> closes) {
        return new SeedMarketInputs(Map.of(), closes);
    }
}
