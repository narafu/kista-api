package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;

class CapitalLedgerTimelineTest {

    private static final UUID CYCLE = UUID.randomUUID();

    private static BigDecimal bd(long v) { return BigDecimal.valueOf(v); }

    private static CyclePosition pos(UUID id, String createdAt, long deposit, long holdings, Long avg) {
        return aCyclePosition()
                .id(id)
                .strategyCycleId(CYCLE)
                .deposit(bd(deposit))
                .avgPrice(avg == null ? null : bd(avg))
                .holdings(bd(holdings))
                .createdAt(Instant.parse(createdAt))
                .build();
    }

    private static CycleCapitalEvent ev(UUID posId, String at, long dep, long hold, long principal) {
        return new CycleCapitalEvent(UUID.randomUUID(), CYCLE, posId,
                dep >= 0 ? CycleCapitalEvent.Kind.INJECT : CycleCapitalEvent.Kind.WITHDRAW,
                bd(dep), bd(hold), bd(principal), Instant.parse(at));
    }

    @Test
    void restore_singleInjection_splitsRowAtEventTime() {
        UUID id = UUID.randomUUID();
        var r = pos(id, "2026-06-10T00:00:00Z", 15000, 0, null);
        var out = CapitalLedgerTimeline.restore(List.of(r), List.of(ev(id, "2026-06-20T01:00:00Z", 5000, 0, 5000)));

        assertThat(out).hasSize(2);
        assertThat(out.get(0).createdAt()).isEqualTo(Instant.parse("2026-06-10T00:00:00Z"));
        assertThat(out.get(0).deposit()).isEqualByComparingTo("10000");
        assertThat(out.get(1).createdAt()).isEqualTo(Instant.parse("2026-06-20T01:00:00Z"));
        assertThat(out.get(1).deposit()).isEqualByComparingTo("15000");
        assertThat(out.get(1).id()).isEqualTo(id);
    }

    @Test
    void restore_twoEventsOnSameRow() {
        UUID id = UUID.randomUUID();
        var r = pos(id, "2026-06-10T00:00:00Z", 14000, 15, 100L);
        var out = CapitalLedgerTimeline.restore(List.of(r), List.of(
                ev(id, "2026-06-21T01:00:00Z", -1000, 0, -1000),
                ev(id, "2026-06-20T01:00:00Z", 5000, 5, 5000)));

        assertThat(out).hasSize(3);
        assertThat(out.get(0).deposit()).isEqualByComparingTo("10000");
        assertThat(out.get(0).holdings()).isEqualByComparingTo("10");
        assertThat(out.get(1).deposit()).isEqualByComparingTo("15000");
        assertThat(out.get(1).holdings()).isEqualByComparingTo("15");
        assertThat(out.get(2).deposit()).isEqualByComparingTo("14000");
        assertThat(out.get(2).holdings()).isEqualByComparingTo("15");
    }

    @Test
    void restore_withdrawal() {
        UUID id = UUID.randomUUID();
        var r = pos(id, "2026-06-10T00:00:00Z", 7000, 0, null);
        var out = CapitalLedgerTimeline.restore(List.of(r), List.of(ev(id, "2026-06-20T01:00:00Z", -3000, 0, -3000)));

        assertThat(out.get(0).deposit()).isEqualByComparingTo("10000");
        assertThat(out.get(1).deposit()).isEqualByComparingTo("7000");
    }

    @Test
    void restore_noEvents_returnsSameOrder() {
        var a = pos(UUID.randomUUID(), "2026-06-10T00:00:00Z", 1, 0, null);
        var b = pos(UUID.randomUUID(), "2026-06-11T00:00:00Z", 2, 0, null);
        assertThat(CapitalLedgerTimeline.restore(List.of(a, b), List.of())).containsExactly(a, b);
    }

    @Test
    void restore_eventOnUnknownRow_ignored() {
        var a = pos(UUID.randomUUID(), "2026-06-10T00:00:00Z", 1, 0, null);
        assertThat(CapitalLedgerTimeline.restore(List.of(a),
                List.of(ev(UUID.randomUUID(), "2026-06-20T01:00:00Z", 5, 0, 5)))).containsExactly(a);
    }

    @Test
    void principalDeltaAfter_bucketsByKst() {
        var e = ev(UUID.randomUUID(), "2026-06-19T15:30:00Z", 5000, 0, 5000); // KST 06-20 00:30
        assertThat(CapitalLedgerTimeline.principalDeltaAfter(List.of(e), LocalDate.of(2026, 6, 19))).isEqualByComparingTo("5000");
        assertThat(CapitalLedgerTimeline.principalDeltaAfter(List.of(e), LocalDate.of(2026, 6, 20))).isEqualByComparingTo("0");
    }

    @Test
    void bookValue_nullAvgPrice_isDeposit() {
        assertThat(CapitalLedgerTimeline.bookValue(pos(UUID.randomUUID(), "2026-06-10T00:00:00Z", 3000, 0, null)))
                .isEqualByComparingTo("3000");
    }

    @Test
    void openBasisRealized_vrRollover_onlySoldPart() {
        var first = pos(UUID.randomUUID(), "2026-06-10T00:00:00Z", 5000, 50, 100L);
        var last = pos(UUID.randomUUID(), "2026-06-20T00:00:00Z", 6200, 40, 100L);
        assertThat(CapitalLedgerTimeline.openBasisRealized(bd(10000), List.of(first, last), List.of(), Set.of())).isEqualByComparingTo("200");
    }

    @Test
    void openBasisRealized_sellAllThenRebuy_premiumNotCarried() {
        // 개장: 예수금 100 + 10주(평단 50, 시가 62) = 720, D = 120 → 전량 70 매도 후 3주 70 재매수
        var open = pos(UUID.randomUUID(), "2026-06-10T00:00:00Z", 100, 10, 50L);
        var soldOut = pos(UUID.randomUUID(), "2026-06-11T00:00:00Z", 800, 0, null);
        var rebought = pos(UUID.randomUUID(), "2026-06-12T00:00:00Z", 590, 3, 70L);
        // 실현 = 10 × (70 − 62) = 80, 재매수분 원가는 체결가 그대로
        assertThat(CapitalLedgerTimeline.openBasisRealized(bd(720), List.of(open, soldOut, rebought), List.of(), Set.of())).isEqualByComparingTo("80");
    }

    @Test
    void openBasisRealized_noHoldingsAtOpen_premiumDropped() {
        // 보유 0 개장인데 개장 평가(1,000)와 첫 행 예수금(900)이 어긋난 경우 — 차이는 승계 보유분 프리미엄이 아니므로 매수 후 이어지지 않는다
        var open = pos(UUID.randomUUID(), "2026-06-10T00:00:00Z", 900, 0, null);
        var bought = pos(UUID.randomUUID(), "2026-06-11T00:00:00Z", 600, 3, 100L);
        assertThat(CapitalLedgerTimeline.openBasisRealized(bd(1000), List.of(open, bought), List.of(), Set.of())).isEqualByComparingTo("-100");
    }

    @Test
    void openBasisRealized_firstRowMutated_noDoubleCount() {
        UUID f = UUID.randomUUID();
        var first = pos(f, "2026-06-10T00:00:00Z", 15000, 0, null);
        var last = pos(UUID.randomUUID(), "2026-06-20T00:00:00Z", 12600, 30, 100L);
        var events = List.of(ev(f, "2026-06-10T01:00:00Z", 5000, 0, 5000));
        // 개장 평가 10,000(원본 행 장부 10,000) — 이력 5,000 제외
        assertThat(CapitalLedgerTimeline.openBasisRealized(bd(10000), List.of(first, last), events, Set.of())).isEqualByComparingTo("600");
    }

    @Test
    void openBasisRealized_shareWithdrawalAtAvgCost_noFakeRealized() {
        // 개장: 예수금 100 + 10주(평단 50, 시가 62) = 720, D = 120 → 4주를 평단 원가(200)로 인출, 매매 없음
        UUID r = UUID.randomUUID();
        var row = pos(r, "2026-06-10T00:00:00Z", 100, 6, 50L);
        var events = List.of(ev(r, "2026-06-11T01:00:00Z", 0, -4, -200));
        assertThat(CapitalLedgerTimeline.openBasisRealized(bd(720), List.of(row), events, Set.of())).isEqualByComparingTo("0");
    }

    @Test
    void openBasisRealized_withdrawAllShares_noFakeRealized() {
        UUID r = UUID.randomUUID();
        var row = pos(r, "2026-06-10T00:00:00Z", 100, 0, null);
        var events = List.of(ev(r, "2026-06-11T01:00:00Z", 0, -10, -500));
        assertThat(CapitalLedgerTimeline.openBasisRealized(bd(720), List.of(row), events, Set.of())).isEqualByComparingTo("0");
    }

    @Test
    void openBasisRealized_shareWithdrawalThenSell_onlySaleRealized() {
        // 개장 D = 120 (10주, 주당 12) → 4주 인출(D 48 같이 빠짐) → 다음 날 6주 중 3주를 70에 매도
        UUID r = UUID.randomUUID();
        var open = pos(r, "2026-06-10T00:00:00Z", 100, 6, 50L);
        var sold = pos(UUID.randomUUID(), "2026-06-12T00:00:00Z", 310, 3, 50L);
        var events = List.of(ev(r, "2026-06-11T01:00:00Z", 0, -4, -200));
        // 실현 = 3 × (70 − 62) = 24
        assertThat(CapitalLedgerTimeline.openBasisRealized(bd(720), List.of(open, sold), events, Set.of())).isEqualByComparingTo("24");
    }

    // ── 주식분할 환산 ─────────────────────────────

    // 개장: 100주, 평단 10, 종가 12 → 평가 1,200, D = 200
    private static final CyclePosition BEFORE_MERGE = pos(UUID.randomUUID(), "2026-06-10T00:00:00Z", 0, 100, 10L);

    private static BigDecimal realizedAfterMerge(UUID conversionId, List<CyclePosition> rows, List<CycleCapitalEvent> events) {
        return CapitalLedgerTimeline.openBasisRealized(bd(1200), rows, events, Set.of(conversionId));
    }

    @Test
    void 병합_환산은_실현손익을_만들지_않는다() {
        var converted = pos(UUID.randomUUID(), "2026-06-11T00:00:00Z", 0, 50, 20L);
        assertThat(realizedAfterMerge(converted.id(), List.of(BEFORE_MERGE, converted), List.of())).isEqualByComparingTo("0");
    }

    @Test
    void 환산_뒤_절반을_팔면_프리미엄_절반만_실현한다() {
        var converted = pos(UUID.randomUUID(), "2026-06-11T00:00:00Z", 0, 50, 20L);
        var sold = pos(UUID.randomUUID(), "2026-06-12T00:00:00Z", 700, 25, 20L);
        // 개장 시가 12는 환산 뒤 24 → 실현 = 25 × (28 − 24)
        assertThat(realizedAfterMerge(converted.id(), List.of(BEFORE_MERGE, converted, sold), List.of())).isEqualByComparingTo("100");
    }

    @Test
    void 환산_뒤_주식_인출도_이중_계산하지_않는다() {
        // 환산 행에 인출 이력이 붙는다 — 50주 중 20주를 평단 원가(400)로 인출, 매매 없음
        UUID id = UUID.randomUUID();
        var converted = pos(id, "2026-06-11T00:00:00Z", 0, 30, 20L);
        var withdrawal = List.of(ev(id, "2026-06-11T05:00:00Z", 0, -20, -400));
        assertThat(realizedAfterMerge(id, List.of(BEFORE_MERGE, converted), withdrawal)).isEqualByComparingTo("0");
        // 이어서 15주를 28에 매도 → 실현 = 15 × (28 − 24)
        var sold = pos(UUID.randomUUID(), "2026-06-12T00:00:00Z", 420, 15, 20L);
        assertThat(realizedAfterMerge(id, List.of(BEFORE_MERGE, converted, sold), withdrawal)).isEqualByComparingTo("60");
    }

    @Test
    void 끝수_대금은_원금이_아니라_실현손익이다() {
        var converted = pos(UUID.randomUUID(), "2026-06-11T00:00:00Z", 0, 50, 20L);
        var cashInLieu = pos(UUID.randomUUID(), "2026-06-12T00:00:00Z", 15, 50, 20L);
        assertThat(realizedAfterMerge(converted.id(), List.of(BEFORE_MERGE, converted, cashInLieu), List.of())).isEqualByComparingTo("15");
    }

    @Test
    void 병합으로_보유가_0이_되면_프리미엄도_남지_않는다() {
        // 100주가 1주 미만이 돼 개장 평가와 같은 1,200을 현금으로 받았다 — 손익 0
        var converted = pos(UUID.randomUUID(), "2026-06-11T00:00:00Z", 1200, 0, null);
        assertThat(realizedAfterMerge(converted.id(), List.of(BEFORE_MERGE, converted), List.of())).isEqualByComparingTo("0");
    }
}
