package com.kista.tradingcore.trading.application.service.support;

import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyCurrentBase;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.time.KstDays;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.trading.domain.model.StrategyOrderView;
import com.kista.tradingcore.trading.domain.model.CycleHistoryQuery;
import com.kista.tradingcore.trading.domain.model.StrategyOrderFilter;
import com.kista.tradingcore.trading.domain.model.StrategyOrderPageQuery;
import com.kista.tradingcore.trading.domain.model.CycleHistoryView;
import com.kista.tradingcore.trading.domain.model.StrategySeedPreview;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 전략(사이클) 기준 조회 전용 — 시드 미리보기, 거래 이력, 주문 내역 (stats에서 이관됐던 전략 소유 read)
@Service
@RequiredArgsConstructor
public class StrategyHistoryQueryService {

    private final AccountPort accountPort;
    private final StrategyStore strategyStore;
    private final CyclePositionStore cyclePositionStore;
    private final OrderStore orderStore;
    private final CycleOrderStrategies cycleStrategies;
    private final PrivacyTradePort privacyTradePort;
    private final MarketDataClient marketData; // 전일종가 공용 시세
    private final UnassignedCashCalculator unassignedCash; // 가용 예수금 경고용 계좌 미배정 현금(계좌 통화)
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 전략 등록/수정 폼용 최소시드·기준가 미리보기 — register()의 minRequiredDeposit 계산과 동일 경로
    // 시세 HTTP(requireLatestClose) 호출 포함 → 트랜잭션 없이 실행 (register()와 동일 이유)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StrategySeedPreview strategySeedPreview(
            UUID accountId, UUID requesterId,
            StrategyType type, StrategyTicker ticker, int divisionCount) {
        return strategySeedPreview(accountPort.requireOwnedAccount(accountId, requesterId), type, ticker, divisionCount, null);
    }

    // 소유권 검증을 마친 계좌용 — 등록·수정 검증이 같은 계산을 공유한다. excludedStrategyId는 시드 수정 대상(가용 예수금에 자기 원장 포함), 등록은 null
    public StrategySeedPreview strategySeedPreview(Account account, StrategyType type, StrategyTicker ticker, int divisionCount,
                                                   @Nullable UUID excludedStrategyId) {
        // 1단계: 전략 타입별 capability 로드
        CycleOrderStrategy<?> strategy = cycleStrategies.of(type);

        // 2단계: PRIVACY 기준 매매표 조회 — 미리보기는 전일 DB trade_date를 잡지 않도록 스케쥴러 조회와 분리
        PrivacyCurrentBase currentBase = strategy.requiresPrivacyBase()
                ? privacyTradePort.findSeedPreviewBase().orElse(null)
                : null;
        if (strategy.requiresPrivacyBase() && currentBase == null) {
            return new StrategySeedPreview(ticker.name(), null, null, "NO_PRIVACY_BASE", null);
        }
        // PrivacyCycleOrderStrategy.minRequiredDeposit()은 currentCycleStart만 사용 — 나머지 필드는 빈 값
        PrivacyPlan privacyPlan = currentBase != null
                ? new PrivacyPlan(0, null, BigDecimal.ZERO, currentBase.currentCycleStart(), List.of())
                : null;

        // 3단계: 기준가 결정 후 최소 시드 계산 — 실제 첫 주문(holdings=0)과 동일하게 전일종가 사용
        BigDecimal price = strategy.requiresPrivacyBase()
                ? null
                : marketData.requireLatestClose(ticker);
        BigDecimal basePrice = strategy.requiresPrivacyBase()
                ? privacyPlan.currentCycleStart()
                : price;
        BigDecimal minSeed = strategy.minRequiredDeposit(price, privacyPlan, divisionCount);

        return new StrategySeedPreview(ticker.name(), basePrice, minSeed, null, calcAvailableCash(account, excludedStrategyId));
    }

    // 가용 예수금 = 계좌 미배정 현금(UnassignedCashCalculator, 계좌 통화) — 등록 차단이 아닌 폼 경고용
    // MOCK과 조회 실패는 미리보기를 막지 않고 null
    private BigDecimal calcAvailableCash(Account account, @Nullable UUID excludedStrategyId) {
        if (!UnassignedCashCalculator.applies(account.broker())) return null;
        return BrokerCallGuard.tryGet("가용 예수금 조회: accountId=" + account.id(),
                () -> unassignedCash.available(account.id(), account.toBrokerRef(), excludedStrategyId)).orElse(null);
    }

    // 전략(사이클) 기준 거래 이력 조회 — 커서 기반 페이지네이션
    @Transactional(readOnly = true)
    public CursorPage<CycleHistoryView> getByStrategy(UUID strategyId, UUID requesterId,
                                   LocalDate from, LocalDate to, PageQuery page) {
        Currency currency = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId) // 소유권 검증
                .account().broker().getCurrency();
        CycleHistoryQuery query = CycleHistoryQuery.of(
                resolveHistoryFrom(from), resolveHistoryTo(to), page.cursor(), page.fetchSize());
        return CursorPage.of(cyclePositionStore.findByStrategyIdWithCursor(strategyId, query), page.size(),
                CycleHistoryQuery::cursorOf).map(e -> CycleHistoryView.of(e, currency)); // 예수금은 계좌 통화 자릿수로 반올림
    }

    // 전략(사이클) 기준 기간 내 주문 내역 조회 — 사용자 전략 상세 화면용
    @Transactional(readOnly = true)
    public CursorPage<StrategyOrderView> getOrdersByStrategy(UUID strategyId, UUID requesterId, StrategyOrderFilter filter, PageQuery page) {
        OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId); // 소유권 검증
        StrategyOrderPageQuery query = StrategyOrderPageQuery.of(strategyId, filter, page.cursor(), page.fetchSize());
        return CursorPage.of(orderStore.findPageByStrategy(query), page.size(), StrategyOrderPageQuery::cursorOf);
    }

    // 이력 조회 커서 경계 — KST 자정 (stats getByAccount와 동일 규칙, 모듈 경계라 헬퍼 중복 유지)
    private Instant resolveHistoryFrom(LocalDate from) {
        return from != null ? from.atStartOfDay(TimeZones.KST).toInstant() : Instant.EPOCH;
    }

    private Instant resolveHistoryTo(LocalDate to) {
        var resolved = to != null ? to : LocalDate.now(clock);
        return KstDays.endExclusive(resolved); // to 당일 포함
    }
}
