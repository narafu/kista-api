package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.stats.domain.model.CyclePerformance;
import com.kista.tradingcore.stats.domain.model.CycleStatusFilter;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

// 사이클 성과 목록 — 이력 확인이 목적이라 모의계좌 포함 전체, keyset 페이지
@Service
public class CyclePerformanceService {

    private final StrategyCyclePort strategyCyclePort;
    private final CyclePositionPort cyclePositionPort;
    private final CycleLedgerLoader ledgerLoader;

    CyclePerformanceService(StrategyCyclePort strategyCyclePort, CyclePositionPort cyclePositionPort,
                            CycleLedgerLoader ledgerLoader) {
        this.strategyCyclePort = strategyCyclePort;
        this.cyclePositionPort = cyclePositionPort;
        this.ledgerLoader = ledgerLoader;
    }

    // type/accountId/ticker/status 각각 null이면 해당 조건 미적용 (AND 조합). 타 사용자 accountId는 빈 결과.
    // 결과 캐시를 타지 않는 매 요청 직접 조회 — keyset 쿼리가 페이지 행만 읽고, 원금·성과 계산도 그 행들에 대해서만 한다
    public CursorPage<CyclePerformance> getCyclePerformances(UUID userId, StrategyType type, UUID accountId,
                                                             StrategyTicker ticker, CycleStatusFilter status, PageQuery page) {
        StrategyCyclePageQuery query = StrategyCyclePageQuery.of(userId, type, accountId, ticker,
                status == null ? null : status.matches(true), page.cursor(), page.fetchSize());
        CursorPage<StrategyCycle> cycles = CursorPage.of(strategyCyclePort.findPageByUser(query), page.size(),
                StrategyCyclePageQuery::cursorOf);
        if (cycles.items().isEmpty()) return new CursorPage<>(List.of(), null, false);

        // 페이지 행에 필요한 것만 일괄 조회 (N+1 방지) — 전략·계좌 통화·투자금 이력
        List<CycleView> views = ledgerLoader.viewsOf(userId, cycles.items());
        // 미종료 사이클의 최신 포지션을 일괄 조회
        Set<UUID> openCycleIds = views.stream().filter(v -> !v.closed())
                .map(v -> v.cycle().id()).collect(Collectors.toSet());
        Map<UUID, CyclePosition> latestPositions = openCycleIds.isEmpty()
                ? Map.of() : cyclePositionPort.findLatestByCycleIds(openCycleIds);
        return new CursorPage<>(views.stream().map(v -> toPerformance(v, latestPositions)).toList(),
                cycles.nextCursor(), cycles.hasMore());
    }

    private CyclePerformance toPerformance(CycleView v, Map<UUID, CyclePosition> latestPositions) {
        StrategyCycle c = v.cycle();
        // 종료 금액(종료 사이클) 또는 최신 스냅샷 평가액(진행 중)
        BigDecimal endAmount = v.closed() ? c.endAmount()
                : Optional.ofNullable(latestPositions.get(c.id())).map(CyclePosition::totalAssetWithAvgPriceFallback).orElse(null);
        BigDecimal rawPrincipal = v.principal();
        BigDecimal rawPnl = endAmount != null ? endAmount.subtract(rawPrincipal) : null;
        // 원금이 0 이하인 사이클(VR 적립식 등)은 수익률이 정의되지 않는다. 수익률은 반올림 전 값으로 계산한다.
        BigDecimal returnRate = (rawPnl != null && rawPrincipal.signum() > 0)
                ? rawPnl.divide(rawPrincipal, 4, RoundingMode.HALF_UP) : null;
        // 응답 금액은 사이클 통화 자릿수로 반올림하고 손익은 반올림된 값끼리 뺀다
        Currency currency = v.currency();
        BigDecimal principal = currency.round(rawPrincipal);
        BigDecimal pnl = endAmount != null ? currency.round(endAmount).subtract(principal) : null;
        return new CyclePerformance(c.id(), v.strategy().accountId(), v.strategy().type().name(),
                v.strategy().ticker() != null ? v.strategy().ticker().name() : null,
                c.startDate(), c.endDate(), pnl, returnRate, currency);
    }
}
