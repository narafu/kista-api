package com.kista.tradingcore.privacy.adapter.out.persistence;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.privacy.domain.model.PrivacyBasePageQuery;
import com.kista.tradingcore.privacy.domain.model.PrivacyOrderAddCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 관리자 기준 매매표 목록의 cycleBoundary·yearlyReset(종목 전체 이력 기준 SQL 윈도우 판정)과 기간·커서 필터 — 실 DB, 테스트 트랜잭션 롤백
@Import(PrivacyTradePersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD)
class PrivacyTradePersistenceAdapterDbTest extends DataJpaTestBase {

    // 운영 데이터와 겹치지 않도록 먼 미래 — 모든 조회는 이 하한을 건다
    static final LocalDate FLOOR = LocalDate.of(2097, 1, 1);

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PrivacyTradePersistenceAdapter adapter;

    @BeforeEach
    void seed() {
        // SOXL: 첫 행 / 해 첫 경계+1만(재설정) / 경계(재설정 아님) / 같은 해 두 번째 1만 경계 / 경계 없음 / 다음 해 첫 경계가 1만 아님 / 다음 해 두 번째 1만 경계
        insert("2097-12-30", "SOXL", "12000");
        insert("2098-01-05", "SOXL", "10000");
        insert("2098-02-02", "SOXL", "10500");
        insert("2098-03-02", "SOXL", "10000");
        insert("2098-03-03", "SOXL", "10000");
        insert("2099-01-05", "SOXL", "9000");
        insert("2099-02-01", "SOXL", "10000");
        // TQQQ: SOXL과 같은 날짜, 시작금액이 1만이어도 종목 첫 행이면 false, 재설정 행이 없는 종목
        insert("2098-01-05", "TQQQ", "10000");
        insert("2098-01-06", "TQQQ", "10000");
    }

    private PrivacyBasePageQuery query(LocalDate from, LocalDate to, boolean since, LocalDate cursorDate, UUID cursorId, Integer limit) {
        return new PrivacyBasePageQuery(from, to, since, cursorDate, cursorId, limit);
    }

    // "날짜:종목" → "경계/재설정" 문자열 목록 (정렬 순서 그대로)
    private static List<String> flags(List<PrivacyTradeBaseView> views) {
        return views.stream()
                .map(v -> v.releaseDate() + ":" + v.ticker() + ":" + v.cycleBoundary() + "/" + v.yearlyReset()).toList();
    }

    // 화면이 추가 직후 그 주문을 수정·삭제하려면 응답에 id가 있어야 한다
    @Test
    void 추가한_주문의_id가_결과에_실린다() {
        UUID baseId = adapter.findPageForAdmin(query(FLOOR, null, false, null, null, 1)).getFirst().id();

        PrivacyTradeBaseView view = adapter.addOrder(baseId,
                new PrivacyOrderAddCommand(OrderDirection.BUY, OrderType.LOC, new BigDecimal("29.00"), 1));

        assertThat(view.orders()).isNotEmpty().allSatisfy(order -> assertThat(order.id()).isNotNull());
    }

    @Test
    void 경계와_연초재설정을_종목_전체_이력으로_판정한다() {
        var result = adapter.findPageForAdmin(query(FLOOR, null, false, null, null, null));

        assertThat(flags(result)).containsExactlyInAnyOrder(
                "2097-12-30:SOXL:false/false", // 종목 첫 행
                "2098-01-05:SOXL:true/true",   // 해 첫 경계 + 1만
                "2098-02-02:SOXL:true/false",  // 경계지만 1만 아님
                "2098-03-02:SOXL:true/false",  // 1만이지만 그 해 두 번째 경계
                "2098-03-03:SOXL:false/false", // 시작금액 동일 → 경계 아님
                "2099-01-05:SOXL:true/false",  // 해 첫 경계지만 1만 아님
                "2099-02-01:SOXL:true/false",  // 1만이지만 그 해 두 번째 경계
                "2098-01-05:TQQQ:false/false", // 다른 종목은 독립 — 첫 행
                "2098-01-06:TQQQ:false/false");
    }

    @Test
    void 정렬은_발행일_내림차순이고_주문_명세를_함께_싣는다() {
        var result = adapter.findPageForAdmin(query(FLOOR, null, false, null, null, null));

        assertThat(result).extracting(PrivacyTradeBaseView::releaseDate).isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(result).allSatisfy(v -> assertThat(v.orders()).hasSize(1));
    }

    @Test
    void 기간이_경계_행에서_시작해도_플래그는_전체_이력_기준이다() {
        // from이 SOXL 경계 행(2098-02-02) 자체 — 창 안에 직전 행이 없어도 true
        var fromBoundary = adapter.findPageForAdmin(query(LocalDate.of(2098, 2, 2), LocalDate.of(2098, 3, 2), false, null, null, null));
        assertThat(flags(fromBoundary)).containsExactly("2098-03-02:SOXL:true/false", "2098-02-02:SOXL:true/false");

        // from이 연초 재설정 행(2098-01-05) 자체 — 재설정도 유지
        var fromReset = adapter.findPageForAdmin(query(LocalDate.of(2098, 1, 5), LocalDate.of(2098, 1, 5), false, null, null, null));
        assertThat(flags(fromReset)).containsExactlyInAnyOrder("2098-01-05:SOXL:true/true", "2098-01-05:TQQQ:false/false");
    }

    @Test
    void sinceYearlyReset은_종목별_최근_재설정일_이후만_남기고_재설정이_없는_종목은_전부_유지한다() {
        var result = adapter.findPageForAdmin(query(FLOOR, null, true, null, null, null));

        // SOXL 최근 재설정일 = 2098-01-05(2099에는 재설정 없음) → 그 이전 2097-12-30 제외, TQQQ는 재설정 없음 → 전부
        assertThat(flags(result)).doesNotContain("2097-12-30:SOXL:false/false")
                .contains("2098-01-05:SOXL:true/true", "2099-02-01:SOXL:true/false",
                        "2098-01-05:TQQQ:false/false", "2098-01-06:TQQQ:false/false")
                .hasSize(8);
    }

    @Test
    void 커서_다음_페이지는_정렬_순서상_뒤_행만_돌려준다() {
        var first = adapter.findPageForAdmin(query(FLOOR, null, false, null, null, 3));
        assertThat(first).hasSize(3);
        var last = first.getLast();

        var second = adapter.findPageForAdmin(query(FLOOR, null, false, last.releaseDate(), last.id(), 3));

        assertThat(second).hasSize(3);
        var all = adapter.findPageForAdmin(query(FLOOR, null, false, null, null, null));
        assertThat(second).extracting(PrivacyTradeBaseView::id).containsExactlyElementsOf(
                all.subList(3, 6).stream().map(PrivacyTradeBaseView::id).toList());
    }

    @Test
    void 기간_조회는_SOXL_기준표를_적용_거래일_키로_주문과_함께_돌려준다() {
        // 거래일 2098-01-06 ~ 2098-03-03 → 발행일 2098-01-05 ~ 2098-03-02 (TQQQ 행·구간 밖 발행일 제외)
        var trades = adapter.findTradesBetween(LocalDate.of(2098, 1, 6), LocalDate.of(2098, 3, 3));

        assertThat(trades).containsOnlyKeys(LocalDate.of(2098, 1, 6), LocalDate.of(2098, 2, 3), LocalDate.of(2098, 3, 3));
        assertThat(trades.get(LocalDate.of(2098, 1, 6)).trades()).singleElement().satisfies(t -> {
            assertThat(t.tradeDate()).isEqualTo(LocalDate.of(2098, 1, 6));
            assertThat(t.ticker()).isEqualTo(StrategyTicker.SOXL);
        });
        // 단건 조회와 같은 표
        assertThat(trades.get(LocalDate.of(2098, 2, 3)))
                .isEqualTo(adapter.findTodayTrade(LocalDate.of(2098, 2, 3)).orElseThrow());
    }

    private void insert(String releaseDate, String ticker, String cycleStart) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading_ref.privacy_trade_bases (id, release_date, ticker, current_cycle_start, current_cycle_realized_pnl, avg_price, holdings, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, now())",
                id, LocalDate.parse(releaseDate), StrategyTicker.valueOf(ticker).name(), new BigDecimal(cycleStart), BigDecimal.ZERO, new BigDecimal("30.00"), 5);
        jdbcTemplate.update(
                "INSERT INTO trading_ref.privacy_trade_base_orders (id, privacy_trade_id, direction, order_type, price, quantity) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), id, OrderDirection.BUY.name(), OrderType.LOC.name(), new BigDecimal("30.00"), 3);
    }
}
