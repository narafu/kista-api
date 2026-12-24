package com.kista.tradingcore.trading.application.service;

import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.adapter.out.persistence.DcaExecutionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.domain.model.DcaExecutionFilter;
import com.kista.tradingcore.trading.domain.model.DcaExecutionPageQuery;
import com.kista.tradingcore.trading.domain.model.DcaExecutionRanked;
import com.kista.tradingcore.trading.domain.model.DcaExecutionRow;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DcaExecutionQueryService {

    private final StrategyStore strategyStore;
    private final AccountPort accountPort;
    private final DcaExecutionStore dcaExecutionStore;
    private final OrderStore orderStore;
    private final MarketCalendarPort marketCalendarPort;

    // DCA 회차 이력 keyset 페이지 (거래일 DESC, 현재 버전 규칙 순서, 삭제 규칙 맨 뒤) — 소유권·DCA 타입 검증 포함
    @Transactional(readOnly = true)
    public CursorPage<DcaExecutionRow> list(UUID strategyId, UUID requesterId, DcaExecutionFilter filter, PageQuery page) {
        Strategy strategy = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId).strategy();
        if (!strategy.isDca()) throw new IllegalArgumentException("DCA 전략이 아닙니다.");

        // 쿼리가 계산한 규칙 순위를 함께 받는다(커서 순위의 단일 출처)
        List<DcaExecutionRanked> ranked = dcaExecutionStore.findPage(
                DcaExecutionPageQuery.of(strategyId, filter, page.cursor(), page.fetchSize()));

        // ORDERED 회차의 주문을 1회 조회로 합친다
        List<UUID> orderIds = ranked.stream().map(r -> r.execution().orderId()).filter(Objects::nonNull).toList();
        Map<UUID, Order> orders = orderIds.isEmpty() ? Map.of()
                : orderStore.findAllByIds(orderIds).stream().collect(Collectors.toMap(Order::id, Function.identity()));

        return CursorPage.of(ranked, page.size(), r -> DcaExecutionPageQuery.cursorOf(r.execution(), r.rank()))
                .map(r -> new DcaExecutionRow(r.execution(), marketCalendarPort.usSessionDateOf(r.execution().tradeDate()),
                        r.execution().orderId() == null ? null : orders.get(r.execution().orderId())));
    }
}
