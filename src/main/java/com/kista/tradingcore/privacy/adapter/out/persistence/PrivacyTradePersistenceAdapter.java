package com.kista.tradingcore.privacy.adapter.out.persistence;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.privacy.domain.model.*;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
class PrivacyTradePersistenceAdapter implements PrivacyTradePort {

    // BUY → SELL, BUY는 price 내림차순, SELL은 price 오름차순 (제네릭 헬퍼 — 도메인/엔티티 공용)
    private static <T> Comparator<T> orderSort(Function<T, OrderDirection> dirFn,
                                               Function<T, BigDecimal> priceFn) {
        return Comparator.<T, Integer>comparing(t -> dirFn.apply(t) == OrderDirection.BUY ? 0 : 1)
                .thenComparing((a, b) -> dirFn.apply(a) == OrderDirection.BUY
                        ? priceFn.apply(b).compareTo(priceFn.apply(a))
                        : priceFn.apply(a).compareTo(priceFn.apply(b)));
    }

    private static final Comparator<FidaPlannedOrder> ORDER_SORT =
            orderSort(FidaPlannedOrder::direction, FidaPlannedOrder::price);

    // 주문 표시 정렬 (엔티티용 — 동일 기준)
    private static final Comparator<PrivacyTradeBaseOrderEntity> BASE_ORDER_SORT =
            orderSort(PrivacyTradeBaseOrderEntity::getDirection, PrivacyTradeBaseOrderEntity::getPrice);

    private final PrivacyTradeBaseJpaRepository baseRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final EntityManager entityManager; // 플래그 윈도우 함수 native 조회

    @Override
    @Transactional
    public PrivacyTradeSaveResult saveBaseWithOrders(FidaOrderCommand command) {
        Optional<PrivacyTradeBaseEntity> existing = this.getByReleaseDateAndTicker(command.releaseDate(), command.ticker());

        if (existing.isPresent()) {
            // 동일 (releaseDate, ticker) 존재 — 내용 비교
            PrivacyTradeBaseEntity base = existing.get();
            if (isIdentical(base, command)) {
                return new PrivacyTradeSaveResult(base.getId(), false); // 200
            }
            throw new PrivacyTradeConflictException(
                    "기존 매매표와 내용이 다릅니다: releaseDate=" + command.releaseDate() + ", ticker=" + command.ticker());
        }

        // 신규 저장
        PrivacyTradeBaseEntity base = new PrivacyTradeBaseEntity();
        base.setReleaseDate(command.releaseDate()); // FIDA 발행일 원본 (KST) — 거래일 아님
        base.setTicker(command.ticker());
        base.setCurrentCycleStart(command.currentCycleStart());
        base.setCurrentCycleRealizedPnl(command.currentCycleRealizedPnl());
        base.setAvgPrice(command.avgPrice());
        base.setHoldings(command.holdings());

        // BUY → SELL 순 정렬 후 주문 생성 — cascade로 함께 저장
        List<FidaPlannedOrder> sorted = command.orders().stream().sorted(ORDER_SORT).toList();
        for (FidaPlannedOrder order : sorted) {
            PrivacyTradeBaseOrderEntity baseOrder = new PrivacyTradeBaseOrderEntity();
            baseOrder.setPrivacyBase(base);
            baseOrder.setDirection(order.direction());
            baseOrder.setOrderType(order.orderType());
            baseOrder.setQuantity(order.quantity());
            baseOrder.setPrice(order.price());
            base.getOrders().add(baseOrder);
        }

        return new PrivacyTradeSaveResult(baseRepository.save(base).getId(), true); // 201
    }

    private Optional<PrivacyTradeBaseEntity> getByReleaseDateAndTicker(LocalDate releaseDate, StrategyTicker ticker) {
        return baseRepository.findByReleaseDateAndTicker(releaseDate, ticker); // 발행일 정확 일치
    }

    private boolean isIdentical(PrivacyTradeBaseEntity base, FidaOrderCommand command) {
        if (!sameMoney(base.getCurrentCycleStart(), command.currentCycleStart())) return false;
        if (!sameMoney(base.getCurrentCycleRealizedPnl(), command.currentCycleRealizedPnl())) return false;
        if (!sameMoney(base.getAvgPrice(), command.avgPrice())) return false;
        if (base.getHoldings() != command.holdings()) return false;

        // 주문 비교 — 동일한 정렬 기준으로 맞춘 후 순서대로 비교
        List<PrivacyTradeBaseOrderEntity> existingOrders = base.getOrders().stream()
                .sorted(BASE_ORDER_SORT)
                .toList();
        List<FidaPlannedOrder> incomingOrders = command.orders().stream().sorted(ORDER_SORT).toList();

        if (existingOrders.size() != incomingOrders.size()) return false;
        for (int i = 0; i < existingOrders.size(); i++) {
            PrivacyTradeBaseOrderEntity e = existingOrders.get(i);
            FidaPlannedOrder o = incomingOrders.get(i);
            if (e.getDirection() != o.direction()) return false;
            if (e.getOrderType() != o.orderType()) return false;
            if (!Objects.equals(e.getQuantity(), o.quantity())) return false;
            if (!sameMoney(e.getPrice(), o.price())) return false;
        }
        return true;
    }

    // 금액 컬럼은 전부 numeric(12,2) — Postgres가 저장 시 소수 3자리 이상을 HALF_UP 반올림한다.
    // 멱등 비교도 동일 스케일로 정규화해야 FIDA가 재계산한 평단(예: 115.318)이 저장값(115.32)과
    // 어긋나 409를 내는 오탐을 막는다.
    private static boolean sameMoney(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return a.setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP).compareTo(b.setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP)) == 0;
    }

    @Override
    public Optional<PrivacyCurrentBase> findSeedPreviewBase() {
        // 미리보기는 KST 오늘 거래일 이후에 적용되는 기준표만 사용 — 발행일은 거래일 전날
        return baseRepository
                .findFirstByReleaseDateGreaterThanEqualAndTickerOrderByReleaseDateAsc(
                        PrivacyDates.releaseDateFor(LocalDate.now(clock)), StrategyTicker.SOXL)
                .map(e -> new PrivacyCurrentBase(e.getTicker(), e.getCurrentCycleStart(),
                        PrivacyDates.tradeDateOf(e.getReleaseDate()))); // 발행일 → 적용 거래일
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PrivacyTradeBase> findTodayTrade(LocalDate today) {
        // today는 KST 거래일 — 발행일이 정확히 D-1인 기준표만 사용(없으면 empty, 미래 기준표를 끌어오지 않는다)
        return baseRepository.findWithOrdersByReleaseDateAndTicker(
                        PrivacyDates.releaseDateFor(today), StrategyTicker.SOXL)
                .map(PrivacyTradePersistenceAdapter::toTradeBase);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<LocalDate, PrivacyTradeBase> findTradesBetween(LocalDate fromKstTradeDate, LocalDate toKstTradeDate) {
        // 거래일 구간 → 발행일 구간(각 D-1)으로 한 번에 조회 — 키는 findTodayTrade 파라미터와 같은 KST 거래일
        return baseRepository.findWithOrdersByReleaseDateBetweenAndTicker(
                        PrivacyDates.releaseDateFor(fromKstTradeDate), PrivacyDates.releaseDateFor(toKstTradeDate), StrategyTicker.SOXL)
                .stream()
                .collect(Collectors.toMap(e -> PrivacyDates.tradeDateOf(e.getReleaseDate()),
                        PrivacyTradePersistenceAdapter::toTradeBase));
    }

    private static PrivacyTradeBase toTradeBase(PrivacyTradeBaseEntity entity) {
        LocalDate kstTradeDate = PrivacyDates.tradeDateOf(entity.getReleaseDate()); // 발행일 → 적용 거래일
        List<PrivacyTradeBase.PrivacyTrade> trades = entity.getOrders().stream()
                .sorted(BASE_ORDER_SORT)
                .map(p -> new PrivacyTradeBase.PrivacyTrade(
                        kstTradeDate, entity.getTicker(), p.getOrderType(), p.getDirection(), p.getQuantity(), p.getPrice()))
                .toList();
        return new PrivacyTradeBase(entity.getId(), entity.getAvgPrice(), entity.getHoldings(),
                entity.getCurrentCycleRealizedPnl(), entity.getCurrentCycleStart(), trades);
    }

    // 종목 전체 이력에서 사이클 경계·연초 재설정을 먼저 판정한 뒤(a→b→c→d) 바깥에서 기간·커서 필터를 건다.
    // 경계 = 같은 종목의 직전 발표와 current_cycle_start가 다름(첫 행은 false), 연초 재설정 = 그 해 첫 경계 + 시작금액 10000
    private static final String FLAGS_SQL = """
            WITH a AS (
                SELECT b.id, b.release_date, b.ticker, b.current_cycle_start,
                       COALESCE(b.current_cycle_start <> lag(b.current_cycle_start) OVER w, false) AS boundary
                FROM trading_ref.privacy_trade_bases b
                WINDOW w AS (PARTITION BY b.ticker ORDER BY b.release_date)
            ), b AS (
                SELECT a.*, row_number() OVER (PARTITION BY a.ticker, extract(year FROM a.release_date), a.boundary
                                               ORDER BY a.release_date) AS boundary_rank
                FROM a
            ), c AS (
                SELECT b.*, (b.boundary AND b.boundary_rank = 1 AND b.current_cycle_start = 10000) AS yearly_reset
                FROM b
            ), d AS (
                SELECT c.*, max(CASE WHEN c.yearly_reset THEN c.release_date END) OVER (PARTITION BY c.ticker) AS latest_reset
                FROM c
            )
            SELECT d.id, d.boundary, d.yearly_reset FROM d WHERE 1 = 1""";

    @Override
    @Transactional(readOnly = true)
    public List<PrivacyTradeBaseView> findPageForAdmin(PrivacyBasePageQuery q) {
        // 필터·커서는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩)
        StringBuilder sql = new StringBuilder(FLAGS_SQL);
        Map<String, Object> params = new HashMap<>();
        if (q.from() != null) {
            sql.append(" AND d.release_date >= :from");
            params.put("from", q.from());
        }
        if (q.to() != null) {
            sql.append(" AND d.release_date <= :to");
            params.put("to", q.to());
        }
        // 재설정 행이 없는 종목(latest_reset NULL)은 전체 유지
        if (q.sinceYearlyReset()) {
            sql.append(" AND (d.latest_reset IS NULL OR d.release_date >= d.latest_reset)");
        }
        // keyset: 정렬(release_date DESC, id DESC)상 커서 행 다음만
        if (q.cursorReleaseDate() != null) {
            sql.append(" AND (d.release_date, d.id) < (:cursorDate, :cursorId)");
            params.put("cursorDate", q.cursorReleaseDate());
            params.put("cursorId", q.cursorId());
        }
        sql.append(" ORDER BY d.release_date DESC, d.id DESC");
        if (q.limit() != null) {
            sql.append(" LIMIT :limit");
            params.put("limit", q.limit());
        }
        var query = entityManager.createNativeQuery(sql.toString(), Tuple.class);
        params.forEach(query::setParameter);
        @SuppressWarnings("unchecked")
        List<Tuple> rows = query.getResultList();
        // 주문 명세는 id 목록으로 한 번에 로드(N+1 방지)한 뒤 SQL 정렬 순서대로 재조립
        Map<UUID, PrivacyTradeBaseEntity> byId = baseRepository
                .findWithOrdersByIdIn(rows.stream().map(r -> r.get("id", UUID.class)).toList()).stream()
                .collect(Collectors.toMap(PrivacyTradeBaseEntity::getId, Function.identity()));
        return rows.stream()
                .map(r -> toView(byId.get(r.get("id", UUID.class)), r.get("boundary", Boolean.class), r.get("yearly_reset", Boolean.class)))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PrivacyTradeBaseView findByIdOrThrow(UUID id) {
        return baseRepository.findById(id)
                .map(this::toView)
                .orElseThrow(() -> new NoSuchElementException("PRIVACY 기준 매매표를 찾을 수 없습니다: " + id));
    }

    @Override
    @Transactional
    public PrivacyTradeBaseView updateBase(UUID id, PrivacyBaseUpdateCommand command) {
        PrivacyTradeBaseEntity base = baseRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("PRIVACY 기준 매매표를 찾을 수 없습니다: " + id));
        base.setCurrentCycleStart(command.currentCycleStart());
        base.setCurrentCycleRealizedPnl(command.currentCycleRealizedPnl());
        base.setAvgPrice(command.avgPrice());
        base.setHoldings(command.holdings());
        return toView(base);
    }

    @Override
    @Transactional
    public PrivacyTradeBaseView updateOrder(UUID baseId, UUID orderId, PrivacyOrderUpdateCommand command) {
        PrivacyTradeBaseEntity base = baseRepository.findById(baseId)
                .orElseThrow(() -> new NoSuchElementException("PRIVACY 기준 매매표를 찾을 수 없습니다: " + baseId));
        PrivacyTradeBaseOrderEntity order = base.getOrders().stream()
                .filter(o -> o.getId().equals(orderId))
                .findFirst()
                .orElseThrow(() -> new NoSuchElementException("주문 명세를 찾을 수 없습니다: " + orderId));
        if (order.getDirection() == OrderDirection.BUY && command.quantity() == null) {
            throw new IllegalArgumentException("BUY 주문의 quantity는 null일 수 없습니다.");
        }
        order.setPrice(command.price());
        order.setQuantity(command.quantity());
        return toView(base);
    }

    @Override
    @Transactional
    public PrivacyTradeBaseView addOrder(UUID baseId, PrivacyOrderAddCommand command) {
        PrivacyTradeBaseEntity base = baseRepository.findById(baseId)
                .orElseThrow(() -> new NoSuchElementException("PRIVACY 기준 매매표를 찾을 수 없습니다: " + baseId));
        PrivacyTradeBaseOrderEntity order = new PrivacyTradeBaseOrderEntity();
        order.setPrivacyBase(base);
        order.setDirection(command.direction());
        order.setOrderType(command.orderType());
        order.setPrice(command.price());
        order.setQuantity(command.quantity());
        base.getOrders().add(order);
        return toView(base);
    }

    @Override
    @Transactional
    public PrivacyTradeBaseView deleteOrder(UUID baseId, UUID orderId) {
        PrivacyTradeBaseEntity base = baseRepository.findById(baseId)
                .orElseThrow(() -> new NoSuchElementException("PRIVACY 기준 매매표를 찾을 수 없습니다: " + baseId));
        if (base.getOrders().size() <= 1) {
            throw new IllegalArgumentException("최소 1건의 주문 명세는 남아있어야 합니다.");
        }
        boolean removed = base.getOrders().removeIf(o -> o.getId().equals(orderId));
        if (!removed) {
            throw new NoSuchElementException("주문 명세를 찾을 수 없습니다: " + orderId);
        }
        return toView(base);
    }

    // 엔티티 → 조회 뷰 변환 (관리자 표시용 — 발행일 원본 그대로, 이제 예외가 아니라 규칙)
    private PrivacyTradeBaseView toView(PrivacyTradeBaseEntity e) {
        return toView(e, null, null);
    }

    // 목록 경로는 SQL이 계산한 플래그를 싣고, 단건 경로는 null
    private PrivacyTradeBaseView toView(PrivacyTradeBaseEntity e, @Nullable Boolean cycleBoundary, @Nullable Boolean yearlyReset) {
        List<PrivacyTradeBaseView.OrderLine> orders = e.getOrders().stream()
                .sorted(BASE_ORDER_SORT)
                .map(d -> new PrivacyTradeBaseView.OrderLine(
                        d.getId(), d.getDirection(), d.getOrderType(), d.getPrice(), d.getQuantity()))
                .toList();
        return new PrivacyTradeBaseView(
                e.getId(),
                e.getReleaseDate(),
                e.getTicker().name(),
                e.getCurrentCycleStart(),
                e.getCurrentCycleRealizedPnl(),
                e.getAvgPrice(),
                e.getHoldings(),
                orders,
                cycleBoundary,
                yearlyReset);
    }
}
