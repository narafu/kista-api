package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.stats.domain.model.CyclePerformance;
import com.kista.tradingcore.stats.domain.model.EquityPoint;
import com.kista.tradingcore.stats.domain.model.InvestmentPoint;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsResult;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsScope;
import com.kista.tradingcore.stats.domain.model.StatsSummary;
import com.kista.tradingcore.stats.domain.model.StrategyTypeStats;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// 통계 일별 장부 통합(지침서 13 U4) 동작 보존 골든 — 시드 고정 무작위 포트폴리오를 요약·누적자산 곡선·사이클 성과·투자지수에 넣어
// 결과 전체를 파일과 비교한다. 사이클 교체 4종(연속·공백·시작예정일 전 재설정·지연 롤오버), 후속 없는 종료, createdAt 동률,
// 같은 날 스냅샷 둘·같은 시각 스냅샷, 종가 없는 보유, 투자금 추가·인출(교체일 겹침 포함), 체인 잉여, MOCK 계좌, 조회 범위 밖 스냅샷을 섞는다.
// 골든 파일이 없으면 현재 결과를 써 넣고 실패한다(재실행하면 비교 모드). 리팩토링 커밋에서 기대값을 고쳐 통과시키지 않는다(00-roadmap 9-5).
// 수명: R7 rebase 안전망이다. R7 병합 뒤 이 클래스와 골든 파일을 지운다(13-unassigned-areas "U4 실행 기록" 골든 수명).
// 기대값을 바꾼 커밋: 유효 사이클 규칙 통일(U4, 2026-12-18 사용자 결정) — 바뀐 날과 이유는 13 지침서 "U4 실행 기록".
class StatsDailyBookGoldenTest {

    private static final Path GOLDEN = Path.of("src/test/resources/stats-golden/daily-cycle-book.txt");
    private static final int SCENARIOS = 30;
    private static final LocalDate WINDOW_START = LocalDate.parse("2026-01-05");
    private static final LocalDate TO = LocalDate.parse("2026-03-02");
    private static final Clock CLOCK = Clock.fixed(TO.atTime(12, 0).atZone(TimeZones.KST).toInstant(), TimeZones.KST);

    @Test
    void 통계_결과가_골든과_같다() throws IOException {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < SCENARIOS; i++) {
            Scenario s = Scenario.generate(new Random(20261218L + i));
            out.append("## scenario ").append(i).append('\n');
            new Harness(s).render(out);
        }
        String actual = out.toString();
        if (!Files.exists(GOLDEN)) {
            Files.createDirectories(GOLDEN.getParent());
            Files.writeString(GOLDEN, actual, StandardCharsets.UTF_8);
            fail("골든 파일을 새로 썼다: " + GOLDEN + " — 다시 실행하면 비교한다");
        }
        assertThat(actual).isEqualTo(Files.readString(GOLDEN, StandardCharsets.UTF_8));
    }

    // ── 서비스 실행과 출력 ────────────────────────────────────────────────

    // 시나리오를 인메모리 포트(스텁)에 올리고 통계 진입점을 호출한다
    private static final class Harness {
        private final Scenario s;
        private final StatsServicesFixture stats;
        private final InvestmentPointsQueryService investmentPoints;

        Harness(Scenario s) {
            this.s = s;
            AccountPort accountPort = mock(AccountPort.class);
            StrategyPort strategyPort = mock(StrategyPort.class);
            StrategyCyclePort strategyCyclePort = mock(StrategyCyclePort.class);
            CyclePositionPort cyclePositionPort = mock(CyclePositionPort.class);
            CycleCapitalEventPort cycleCapitalEventPort = mock(CycleCapitalEventPort.class);
            stubPorts(accountPort, strategyPort, strategyCyclePort, cyclePositionPort, cycleCapitalEventPort);
            stats = new StatsServicesFixture(accountPort, strategyPort, strategyCyclePort, cyclePositionPort,
                    cycleCapitalEventPort, CLOCK);
            investmentPoints = new InvestmentPointsQueryService(accountPort, strategyPort, stats.ledgerLoader,
                    cyclePositionPort, CLOCK);
        }

        // DB 어댑터의 정렬 계약을 흉내 낸다: 사이클 createdAt 오름차순, 스냅샷 createdAt 오름차순(동률은 저장 순서)
        private void stubPorts(AccountPort accountPort, StrategyPort strategyPort, StrategyCyclePort strategyCyclePort,
                               CyclePositionPort cyclePositionPort, CycleCapitalEventPort cycleCapitalEventPort) {
            when(accountPort.findByUserId(s.userId)).thenReturn(s.accounts);
            when(accountPort.requireOwnedAccount(any(), any())).thenAnswer(inv -> s.account(inv.getArgument(0)));
            when(strategyPort.findByAccountIds(anyCollection())).thenAnswer(inv -> {
                Collection<UUID> ids = inv.getArgument(0);
                return s.strategies.stream().filter(st -> ids.contains(st.accountId()))
                        .collect(Collectors.groupingBy(Strategy::accountId, LinkedHashMap::new, Collectors.toList()));
            });
            when(strategyPort.findAllByIds(anyCollection())).thenAnswer(inv -> {
                Collection<UUID> ids = inv.getArgument(0);
                return s.strategies.stream().filter(st -> ids.contains(st.id()))
                        .collect(Collectors.toMap(Strategy::id, st -> st));
            });
            when(strategyPort.findByIdOrThrow(any())).thenAnswer(inv -> s.strategies.stream()
                    .filter(st -> st.id().equals(inv.getArgument(0))).findFirst().orElseThrow());
            when(strategyCyclePort.findByStrategyIds(anyCollection())).thenAnswer(inv -> {
                Collection<UUID> ids = inv.getArgument(0);
                return s.cyclesAscending().stream().filter(c -> ids.contains(c.strategyId())).toList();
            });
            when(strategyCyclePort.findPageByUser(any())).thenAnswer(inv -> {
                StrategyCyclePageQuery q = inv.getArgument(0);
                return s.cyclesAscending().reversed().stream().limit(q.limit()).toList();
            });
            when(cyclePositionPort.findByCycleIdsAndRange(anySet(), any(), any())).thenAnswer(inv -> {
                Set<UUID> ids = inv.getArgument(0);
                return s.positionsInRange(inv.getArgument(1), inv.getArgument(2), p -> ids.contains(p.strategyCycleId()));
            });
            when(cyclePositionPort.findByUserAndRange(any(), any(), any())).thenAnswer(inv ->
                    s.positionsInRange(inv.getArgument(1), inv.getArgument(2), _ -> true));
            when(cyclePositionPort.findByStrategyAndRange(any(), any(), any())).thenAnswer(inv -> {
                UUID strategyId = inv.getArgument(0);
                return s.positionsInRange(inv.getArgument(1), inv.getArgument(2),
                        p -> s.cycle(p.strategyCycleId()).strategyId().equals(strategyId));
            });
            when(cyclePositionPort.findLatestByCycleIds(anyCollection())).thenAnswer(inv -> {
                Collection<UUID> ids = inv.getArgument(0);
                Map<UUID, CyclePosition> latest = new HashMap<>();
                for (CyclePosition p : s.positionsAscending()) {
                    if (ids.contains(p.strategyCycleId())) latest.put(p.strategyCycleId(), p);
                }
                return latest;
            });
            when(cycleCapitalEventPort.findByCycleIds(anyCollection())).thenAnswer(inv -> {
                Collection<UUID> ids = inv.getArgument(0);
                return s.events.stream().filter(e -> ids.contains(e.strategyCycleId())).toList();
            });
        }

        void render(StringBuilder out) {
            StatsSummary summary = stats.getSummary(s.userId, Currency.USD);
            out.append("summary realized=").append(summary.totalRealizedPnl())
                    .append(" unrealized=").append(summary.totalUnrealizedPnl())
                    .append(" activePrincipal=").append(summary.activePrincipal())
                    .append(" currencies=").append(summary.availableCurrencies()).append('\n');
            for (StrategyTypeStats t : summary.byType()) {
                out.append("  type ").append(t).append('\n');
            }

            curve(out, "curve all", null, null, null);
            StrategyType firstType = s.strategies.getFirst().type();
            curve(out, "curve " + firstType + " window", firstType, WINDOW_START.plusDays(20), TO.minusDays(7));

            CursorPage<CyclePerformance> page = stats.getCyclePerformances(s.userId, null, null, null, null,
                    PageQuery.of(null, PageQuery.MAX_SIZE));
            out.append("cycles hasMore=").append(page.hasMore()).append('\n');
            for (CyclePerformance p : page.items()) {
                out.append("  ").append(s.label(p.cycleId())).append(' ').append(p.strategyType())
                        .append(' ').append(p.startDate()).append('~').append(p.endDate())
                        .append(" principal=").append(p.startAmount()).append(" end=").append(p.endAmount())
                        .append(" pnl=").append(p.pnl()).append(" rate=").append(p.returnRate())
                        .append(" days=").append(p.durationDays()).append(" closed=").append(p.closed()).append('\n');
            }

            index(out, "index portfolio all", InvestmentPointsScope.PORTFOLIO, null, null, null);
            index(out, "index portfolio window", InvestmentPointsScope.PORTFOLIO, null,
                    WINDOW_START.plusDays(15), TO.minusDays(3));
            for (Strategy st : s.strategies) {
                index(out, "index strategy " + s.label(st.id()), InvestmentPointsScope.STRATEGY, st.id(), null, null);
            }
        }

        private void curve(StringBuilder out, String title, StrategyType type, LocalDate from, LocalDate to) {
            out.append(title).append('\n');
            for (EquityPoint p : stats.getEquityCurve(s.userId, Currency.USD, type, from, to).points()) {
                out.append("  ").append(p.date()).append(' ').append(p.totalAsset()).append(' ')
                        .append(p.principal()).append('\n');
            }
        }

        private void index(StringBuilder out, String title, InvestmentPointsScope scope, UUID strategyId,
                           LocalDate from, LocalDate to) {
            InvestmentPointsResult result = investmentPoints.fetch(s.userId, scope, strategyId, Currency.USD, from, to);
            out.append(title).append(' ').append(result.effectiveFrom()).append('~').append(result.effectiveTo()).append('\n');
            for (InvestmentPoint p : result.points()) {
                out.append("  ").append(p.baseDate()).append(' ').append(p.investmentIndex()).append(' ')
                        .append(p.periodReturn()).append('\n');
            }
        }
    }

    // ── 시나리오 생성 ─────────────────────────────────────────────────────

    private enum Transition { CONTIGUOUS, GAP, PRESTART_RESET, DELAYED_ROLLOVER }

    private static final class Scenario {
        final UUID userId;
        final List<Account> accounts = new ArrayList<>();
        final List<Strategy> strategies = new ArrayList<>();
        final List<StrategyCycle> cycles = new ArrayList<>();
        final List<CyclePosition> positions = new ArrayList<>();
        final List<CycleCapitalEvent> events = new ArrayList<>();
        final Map<UUID, String> labels = new HashMap<>();
        private final Random r;

        private Scenario(Random r) {
            this.r = r;
            this.userId = uuid();
        }

        static Scenario generate(Random r) {
            Scenario s = new Scenario(r);
            int realAccounts = 1 + r.nextInt(2);
            for (int a = 0; a < realAccounts; a++) s.addAccount(a == 0 ? Broker.MERITZ : Broker.TOSS);
            if (r.nextInt(3) == 0) s.addAccount(Broker.MOCK);
            return s;
        }

        private void addAccount(Broker broker) {
            Account account = anAccount().id(uuid()).userId(userId).broker(broker)
                    .appKey("appKey").secretKey("appSecret").build();
            accounts.add(account);
            int strategyCount = 1 + r.nextInt(2);
            for (int i = 0; i < strategyCount; i++) {
                StrategyType type = StrategyType.values()[r.nextInt(StrategyType.values().length)];
                Strategy strategy = aStrategy().id(uuid()).accountId(account.id()).type(type).build();
                labels.put(strategy.id(), "S" + strategies.size());
                strategies.add(strategy);
                addCycles(strategy);
            }
        }

        // 한 전략의 사이클 1~4개 — 교체 방식을 무작위로 고르고, 사이클마다 스냅샷·이력을 만든다
        private void addCycles(Strategy strategy) {
            int count = 1 + r.nextInt(4);
            LocalDate start = WINDOW_START.plusDays(r.nextInt(12));
            StrategyCycle previous = null;
            Transition incoming = null;
            BigDecimal open = money(1_000 + r.nextInt(9_000));
            for (int i = 0; i < count; i++) {
                boolean last = i == count - 1;
                LocalDate end = start.plusDays(4 + r.nextInt(14));
                boolean ended = !last || r.nextBoolean();
                if (!end.isBefore(TO)) {
                    end = null;
                    ended = false;
                    last = true;
                }
                Instant createdAt = createdAt(previous, incoming, start);
                BigDecimal endAmount = ended ? scaled(open, 0.8 + r.nextDouble() * 0.5) : null;
                StrategyCycle cycle = aStrategyCycle().id(uuid()).strategyId(strategy.id())
                        .startAmount(open).openAmount(open).endAmount(endAmount)
                        .startDate(start).endDate(ended ? end : null).createdAt(createdAt).build();
                labels.put(cycle.id(), labels.get(strategy.id()) + "C" + i);
                cycles.add(cycle);
                addPositions(cycle, incoming, open, ended ? end : TO);
                if (last || !ended) break;

                Transition next = Transition.values()[r.nextInt(Transition.values().length)];
                start = next == Transition.GAP ? end.plusDays(1 + r.nextInt(5)) : end;
                // 다음 개장 평가: 종료 금액 그대로·그보다 작게(체인 잉여)·크게
                open = switch (r.nextInt(3)) {
                    case 0 -> endAmount;
                    case 1 -> scaled(endAmount, 0.6 + r.nextDouble() * 0.35);
                    default -> scaled(endAmount, 1.05 + r.nextDouble() * 0.3);
                };
                previous = cycle;
                incoming = next;
            }
        }

        private Instant createdAt(StrategyCycle previous, Transition incoming, LocalDate start) {
            if (previous == null) {
                return kst(start.minusDays(r.nextInt(3)), LocalTime.of(9, r.nextInt(60)));
            }
            if (r.nextInt(12) == 0) return previous.createdAt(); // createdAt 동률 — id로 순서를 가린다
            return switch (incoming) {
                case CONTIGUOUS, DELAYED_ROLLOVER -> kst(previous.endDate(), LocalTime.of(5, r.nextInt(60)));
                case GAP -> kst(start.minusDays(1), LocalTime.of(20, r.nextInt(60)));
                case PRESTART_RESET -> kst(previous.endDate().minusDays(1 + r.nextInt(3)), LocalTime.of(10, r.nextInt(60)));
            };
        }

        // 사이클 스냅샷 — 등록일(createdAt)부터 마지막 날까지 거의 매일. 지연 롤오버는 시작 뒤 1~4일 비운다
        private void addPositions(StrategyCycle cycle, Transition incoming, BigDecimal open, LocalDate lastDay) {
            LocalDate first = cycle.createdAt().atZone(TimeZones.KST).toLocalDate();
            if (incoming == Transition.DELAYED_ROLLOVER) first = cycle.startDate().plusDays(1 + r.nextInt(4));
            double price = 20 + r.nextInt(80);
            BigDecimal holdings = BigDecimal.ZERO;
            List<CyclePosition> created = new ArrayList<>();
            for (LocalDate day = first; !day.isAfter(lastDay.plusDays(lastDay.equals(TO) ? 1 : 0)); day = day.plusDays(1)) {
                if (!day.equals(first) && r.nextInt(8) == 0) continue; // 빠진 날
                price = Math.max(1, price * (1 + r.nextGaussian() * 0.03));
                holdings = r.nextInt(5) == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(1 + r.nextInt(40));
                Instant at = kst(day, LocalTime.of(4 + r.nextInt(12), r.nextInt(60)));
                created.add(addPosition(cycle, open, price, holdings, at));
                if (r.nextInt(15) == 0) created.add(addPosition(cycle, open, price * 1.01, holdings, at.plusSeconds(3_600)));
                if (r.nextInt(40) == 0) created.add(addPosition(cycle, open, price * 0.99, holdings, at)); // 같은 시각
            }
            if (!created.isEmpty() && r.nextInt(3) == 0) addEvents(cycle, created);
        }

        private CyclePosition addPosition(StrategyCycle cycle, BigDecimal open, double price, BigDecimal holdings, Instant at) {
            BigDecimal close = holdings.signum() > 0 && r.nextInt(14) == 0 ? null : money(price);
            BigDecimal avg = r.nextInt(20) == 0 ? null : money(price * (0.9 + r.nextDouble() * 0.2));
            BigDecimal deposit = scaled(open, r.nextDouble() * 0.8);
            CyclePosition p = aCyclePosition().id(uuid()).strategyCycleId(cycle.id()).deposit(deposit)
                    .closingPrice(close).avgPrice(avg).holdings(holdings).createdAt(at).build();
            positions.add(p);
            return p;
        }

        // 투자금 추가·인출 이력 1~2건 — 행 저장 몇 시간 뒤(교체일에 걸릴 수 있다), 보유분 인출도 섞는다
        private void addEvents(StrategyCycle cycle, List<CyclePosition> rows) {
            int count = 1 + r.nextInt(2);
            for (int i = 0; i < count; i++) {
                CyclePosition row = rows.get(r.nextInt(rows.size()));
                boolean inject = r.nextBoolean();
                BigDecimal deposit = money(100 + r.nextInt(400));
                BigDecimal depositDelta = inject ? deposit : deposit.negate();
                BigDecimal holdingsDelta = row.holdings().signum() > 0 && r.nextInt(3) == 0
                        ? BigDecimal.valueOf(inject ? 1 : -1) : BigDecimal.ZERO;
                BigDecimal unit = row.avgPrice() != null ? row.avgPrice() : BigDecimal.TEN;
                events.add(new CycleCapitalEvent(uuid(), cycle.id(), row.id(),
                        inject ? CycleCapitalEvent.Kind.INJECT : CycleCapitalEvent.Kind.WITHDRAW,
                        depositDelta, holdingsDelta, depositDelta.add(holdingsDelta.multiply(unit)),
                        row.createdAt().plusSeconds(60L * (1 + r.nextInt(600)))));
            }
        }

        List<StrategyCycle> cyclesAscending() {
            return cycles.stream().sorted(Comparator.comparing(StrategyCycle::createdAt)).toList();
        }

        List<CyclePosition> positionsAscending() {
            return positions.stream().sorted(Comparator.comparing(CyclePosition::createdAt)).toList();
        }

        List<CyclePosition> positionsInRange(Instant from, Instant to, java.util.function.Predicate<CyclePosition> filter) {
            return positionsAscending().stream()
                    .filter(p -> !p.createdAt().isBefore(from) && p.createdAt().isBefore(to))
                    .filter(filter).toList();
        }

        StrategyCycle cycle(UUID id) {
            return cycles.stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
        }

        Account account(UUID id) {
            return accounts.stream().filter(a -> a.id().equals(id)).findFirst()
                    .orElseThrow(() -> new NoSuchElementException(id.toString()));
        }

        String label(UUID id) {
            return labels.getOrDefault(id, "?");
        }

        private UUID uuid() {
            return new UUID(r.nextLong(), r.nextLong());
        }

        private BigDecimal scaled(BigDecimal base, double factor) {
            return base.multiply(BigDecimal.valueOf(factor)).setScale(2, RoundingMode.HALF_UP);
        }

        private static BigDecimal money(double v) {
            return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
        }

        private static Instant kst(LocalDate date, LocalTime time) {
            return date.atTime(time).atZone(TimeZones.KST).toInstant();
        }
    }
}
