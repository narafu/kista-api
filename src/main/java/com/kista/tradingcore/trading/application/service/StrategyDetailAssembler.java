package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.trading.domain.model.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

// StrategyDetail 조립 SSOT — 조회(StrategyService)와 등록(StrategyCreationService)이 공용해 POST 응답과 GET 값이 어긋나지 않는다
// 트랜잭션은 호출측을 그대로 탄다(@Transactional 없음)
@Component
@RequiredArgsConstructor
class StrategyDetailAssembler {

    private final StrategyVersionPort strategyVersionPort;
    private final StrategyInfiniteDetailPort strategyInfiniteDetailPort;
    private final VrStrategyDetailService vrStrategyDetailService;      // VR 전략 전용 상세 저장·조회
    private final StrategyCyclePort strategyCyclePort;
    private final CyclePositionPort cyclePositionPort;
    private final CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort;
    private final StrategyDcaDetailPort dcaDetailPort;             // DCA 활성 설정 조회
    private final DcaExecutionPort dcaExecutionPort;               // DCA 최근 회차 조회
    private final DcaSummaryAssembler dcaSummaryAssembler;         // DCA 조회 요약 조립
    private final CycleCapitalEventPort cycleCapitalEventPort;     // VR 개장 pool 복원(개장 행에 들어간 현금 조정 되돌림)
    private final MarketCalendarPort marketCalendarPort;           // VR 개장 pool — 조정이 사이클 매매 시작 전인지 판정(VrCycleStart)
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 최신 사이클 개장금액을 조립하고, VR pool은 개장 포지션, 리버스모드는 최신 포지션에서 판단한다. (단건 경로 — 단건 port 호출로 입력 구성 후 assemble 위임)
    StrategyDetail toDetail(Strategy strategy, Currency currency) {
        var latestCycle = strategyCyclePort.findLatestByStrategyId(strategy.id());
        // VR 개장 pool — 주문 계산(CycleOrderComputer)과 같은 규칙: 사이클 중 현금 조정은 다음 롤오버부터
        Optional<BigDecimal> openingPool = strategy.isVr()
                ? latestCycle.map(cycle -> VrOpeningPool.of(cyclePositionPort.findFirstOne(cycle.id())
                        .orElseThrow(() -> new IllegalStateException(
                                "VR 시작 포지션이 없습니다.")), capitalEventsOf(cycle),
                        VrCycleStart.startedAt(cycle, isFirstCycle(cycle, strategyCyclePort.findFirstByStrategyId(strategy.id())),
                                marketCalendarPort, SessionTradeDates.tradeDateResolver(marketCalendarPort))))
                : Optional.empty();

        Integer divisionCount = strategy.isInfinite()
                ? strategyInfiniteDetailPort.findActiveByStrategyId(strategy.id())
                        .map(StrategyInfiniteDetail::divisionCount)
                        .orElse(StrategyDefaults.DEFAULT_DIVISION_COUNT)
                : null;

        Optional<CyclePosition> latestPos = cyclePositionPort.findLatestOneByStrategyId(strategy.id());

        // 리버스모드는 최신 사이클의 최신 INFINITE 상세 기준 — 수동 보정 행(상세 없음)이 최신 포지션이어도 유지된다
        boolean isReverseMode = latestCycle
                .map(cycle -> cyclePositionInfiniteDetailPort.findLatestByCycleId(cycle.id(), 1))
                .flatMap(list -> list.stream().findFirst())
                .map(CyclePositionInfiniteDetail::isReverseMode)
                .orElse(false);

        // VR 전략: 활성 버전 + 최신 사이클 상세를 helper가 합산(openingPool/latestPos 재사용), 램프 시계 기준(최초 사이클 시작일)은 다음 롤오버가 남았을 때만 조회
        VrSummary vrSummary = null;
        if (strategy.isVr()) {
            LocalDate rolloverBase = rolloverBaseDate(strategy, latestCycle);
            LocalDate firstCycleStart = rolloverBase == null ? null
                    : strategyCyclePort.findFirstByStrategyId(strategy.id()).map(StrategyCycle::startDate).orElse(null);
            vrSummary = vrStrategyDetailService.findSummary(strategy.id(), latestCycle, openingPool, latestPos,
                    rolloverBase, firstCycleStart).orElse(null);
        }

        DcaSummary dcaSummary = null;
        if (strategy.isDca()) {
            Map<String, DcaExecution> last = dcaExecutionPort.findLatestByStrategyIds(List.of(strategy.id()))
                    .getOrDefault(strategy.id(), Map.of());
            dcaSummary = latestCycle.flatMap(c -> dcaDetailPort.findActiveByStrategyId(strategy.id())
                    .map(config -> buildDcaSummary(config, last, c, currency, latestPos))).orElse(null);
        }

        return assemble(strategy, latestCycle, openingPool, latestPos, divisionCount, isReverseMode, vrSummary, dcaSummary, currency);
    }

    // DCA 요약 — 규칙별 배치가 판정 가능한 첫 거래일부터 다음 실행 예정일 계산 + 원장 보유·평단
    private DcaSummary buildDcaSummary(DcaStrategyConfig config, Map<String, DcaExecution> lastByRule, StrategyCycle cycle,
                                       Currency currency, Optional<CyclePosition> ledger) {
        return dcaSummaryAssembler.assemble(config, lastByRule, cycle.startDate(), currency, LocalDateTime.now(clock),
                ledger.map(CyclePosition::holdings).orElse(null), ledger.map(CyclePosition::avgPrice).orElse(null));
    }

    // 목록 경로 — 배치 메서드로 Map을 구성한 뒤 전략별 assemble 호출 (전략 수와 무관한 상수 쿼리 수)
    List<StrategyDetail> toDetails(List<Strategy> strategies, Map<UUID, Currency> currencyByAccountId) {
        if (strategies.isEmpty()) return List.of();
        List<UUID> strategyIds = strategies.stream().map(Strategy::id).toList();

        Map<UUID, StrategyCycle> latestCycles = strategyCyclePort.findLatestByStrategyIds(strategyIds);
        List<UUID> cycleIds = latestCycles.values().stream().map(StrategyCycle::id).toList();

        // VR만 개장 포지션 필요 — 해당 전략들의 최신 사이클 ID로만 조회
        List<UUID> vrCycleIds = strategies.stream()
                .filter(Strategy::isVr)
                .map(s -> latestCycles.get(s.id()))
                .filter(Objects::nonNull)
                .map(StrategyCycle::id)
                .toList();
        Map<UUID, CyclePosition> openingPositions = cyclePositionPort.findFirstByCycleIds(vrCycleIds);
        Map<UUID, List<CycleCapitalEvent>> vrCycleEvents = cycleCapitalEventPort.findByCycleIds(vrCycleIds).stream()
                .collect(Collectors.groupingBy(CycleCapitalEvent::strategyCycleId));
        // VR 램프 시계 기준 — VR 전략들의 최초 사이클 배치 조회(1회)
        List<UUID> vrStrategyIds = strategies.stream().filter(Strategy::isVr).map(Strategy::id).toList();
        Map<UUID, StrategyCycle> firstCycles = vrStrategyIds.isEmpty() ? Map.of() : strategyCyclePort.findFirstByStrategyIds(vrStrategyIds);
        Map<UUID, CyclePosition> latestPositions = cyclePositionPort.findLatestByCycleIds(cycleIds);

        Map<UUID, StrategyVersion> activeVersions = strategyVersionPort.findActiveByStrategyIds(strategyIds);
        List<UUID> versionIds = activeVersions.values().stream().map(StrategyVersion::id).toList();
        Map<UUID, StrategyInfiniteDetail> infiniteDetails = strategyInfiniteDetailPort.findByStrategyVersionIds(versionIds);
        // VR은 현재 사이클이 열린 버전(다음 롤오버 예정일 기준)도 함께 읽는다 — 운영 중 재설정 뒤엔 활성 버전과 다르다
        List<UUID> vrVersionIds = Stream.concat(versionIds.stream(), strategies.stream()
                        .filter(Strategy::isVr)
                        .map(s -> latestCycles.get(s.id()))
                        .filter(Objects::nonNull)
                        .map(StrategyCycle::strategyVersionId)
                        .filter(Objects::nonNull))
                .distinct().toList();
        Map<UUID, StrategyVrDetail> vrDetails = vrStrategyDetailService.findVrDetailsByVersionIds(vrVersionIds);
        Map<UUID, StrategyCycleVrDetail> cycleVrDetails = vrStrategyDetailService.findCycleVrDetailsByCycleIds(cycleIds);

        // DCA만 설정·최근 회차 배치 조회 (각 1회)
        List<UUID> dcaIds = strategies.stream().filter(Strategy::isDca).map(Strategy::id).toList();
        Map<UUID, DcaStrategyConfig> dcaConfigs = dcaIds.isEmpty() ? Map.of() : dcaDetailPort.findActiveByStrategyIds(dcaIds);
        Map<UUID, Map<String, DcaExecution>> dcaLast = dcaIds.isEmpty() ? Map.of() : dcaExecutionPort.findLatestByStrategyIds(dcaIds);

        Map<UUID, CyclePositionInfiniteDetail> infinitePositionDetails =
                cyclePositionInfiniteDetailPort.findLatestByCycleIds(cycleIds);

        // VR 롤오버 사이클의 시작일 당일 조정 분류 — 목록 전체에서 날짜별 세션을 한 번만 읽는다
        Function<Instant, LocalDate> tradeDateAt = SessionTradeDates.tradeDateResolver(marketCalendarPort);
        return strategies.stream().map(strategy -> {
            Optional<StrategyCycle> latestCycle = Optional.ofNullable(latestCycles.get(strategy.id()));
            Optional<BigDecimal> openingPool = strategy.isVr()
                    ? latestCycle.map(cycle -> VrOpeningPool.of(Optional.ofNullable(openingPositions.get(cycle.id()))
                            .orElseThrow(() -> new IllegalStateException(
                                    "VR 시작 포지션이 없습니다.")), vrCycleEvents.getOrDefault(cycle.id(), List.of()),
                            VrCycleStart.startedAt(cycle, isFirstCycle(cycle, Optional.ofNullable(firstCycles.get(strategy.id()))),
                                    marketCalendarPort, tradeDateAt)))
                    : Optional.empty();
            Optional<StrategyVersion> activeVersion = Optional.ofNullable(activeVersions.get(strategy.id()));

            Integer divisionCount = strategy.isInfinite()
                    ? activeVersion.map(StrategyVersion::id)
                            .flatMap(versionId -> Optional.ofNullable(infiniteDetails.get(versionId)))
                            .map(StrategyInfiniteDetail::divisionCount)
                            .orElse(StrategyDefaults.DEFAULT_DIVISION_COUNT)
                    : null;

            Optional<CyclePosition> latestPos = latestCycle.flatMap(cycle -> Optional.ofNullable(latestPositions.get(cycle.id())));

            boolean isReverseMode = latestCycle
                    .flatMap(cycle -> Optional.ofNullable(infinitePositionDetails.get(cycle.id())))
                    .map(CyclePositionInfiniteDetail::isReverseMode)
                    .orElse(false);

            VrSummary vrSummary = strategy.isVr()
                    ? activeVersion.map(StrategyVersion::id)
                            .flatMap(versionId -> Optional.ofNullable(vrDetails.get(versionId)))
                            .flatMap(vrDetail -> latestCycle.flatMap(cycle -> Optional.ofNullable(cycleVrDetails.get(cycle.id())))
                                    .map(cycleVr -> vrStrategyDetailService.buildSummary(
                                            vrDetail,
                                            latestCycle.map(StrategyCycle::strategyVersionId).map(vrDetails::get).orElse(vrDetail),
                                            cycleVr, openingPool.orElse(null),
                                            latestPos.map(CyclePosition::deposit).orElse(null),
                                            rolloverBaseDate(strategy, latestCycle),
                                            Optional.ofNullable(firstCycles.get(strategy.id())).map(StrategyCycle::startDate).orElse(null))))
                            .orElse(null)
                    : null;

            DcaSummary dcaSummary = null;
            if (strategy.isDca() && dcaConfigs.containsKey(strategy.id()) && latestCycle.isPresent()) {
                dcaSummary = buildDcaSummary(dcaConfigs.get(strategy.id()), dcaLast.getOrDefault(strategy.id(), Map.of()),
                        latestCycle.get(), currencyByAccountId.get(strategy.accountId()), latestPos);
            }

            return assemble(strategy, latestCycle, openingPool, latestPos, divisionCount, isReverseMode, vrSummary, dcaSummary,
                    currencyByAccountId.get(strategy.accountId()));
        }).toList();
    }

    // 사이클 투자금 이력 — 저장 전 사이클(id 없음)은 이력이 없다
    private List<CycleCapitalEvent> capitalEventsOf(StrategyCycle cycle) {
        return cycle.id() == null ? List.of() : cycleCapitalEventPort.findByCycleIds(List.of(cycle.id()));
    }

    // 다음 롤오버 기준일 — 보관 전략·종료 사이클은 롤오버가 다시 오지 않아 null(지난 날짜를 예정일로 내보내지 않는다)
    // 다음 롤오버 예정일은 사이클 버전 주기(cycleDetail), 표시 설정은 활성 버전 — 시작 후 재설정은 새 버전만 발급해 둘이 다를 수 있다
    private static LocalDate rolloverBaseDate(Strategy strategy, Optional<StrategyCycle> latestCycle) {
        if (strategy.isArchived()) return null;
        return latestCycle.filter(cycle -> !cycle.isEnded()).map(StrategyCycle::startDate).orElse(null);
    }

    // 이미 조회된 입력들을 조합만 하는 순수 조립 메서드 — toDetail/toDetails 공용
    private StrategyDetail assemble(Strategy strategy, Optional<StrategyCycle> latestCycle,
                                     Optional<BigDecimal> openingPool, Optional<CyclePosition> latestPosition,
                                     Integer divisionCount, boolean isReverseMode, VrSummary vrSummary,
                                     DcaSummary dcaSummary, Currency currency) {
        // 응답 금액은 계좌 통화 자릿수로 반올림 — 없으면 null 유지
        BigDecimal initialDeposit = (strategy.isVr()
                ? openingPool
                : latestCycle.map(StrategyCycle::startAmount)).map(currency::round).orElse(null);
        LocalDate startDate = latestCycle.map(StrategyCycle::startDate).orElse(null);

        // 회차는 INFINITE 전용 — 그 외 타입은 null (divisionCount도 INFINITE만 채워진다)
        Double currentRound = !strategy.isInfinite() ? null :
                latestPosition.map(pos -> InfinitePosition.calcCurrentRound(
                        pos.avgPrice(), pos.toBalance().wholeShares(), pos.deposit(),
                        divisionCount)).orElse(null);

        Integer currentHoldings = latestPosition.map(pos -> pos.toBalance().wholeShares()).orElse(null);

        // 진행 중 사이클 여부 — CapitalLedgerService NO_ACTIVE_CYCLE 거절 조건(사이클 없음·최신 사이클 종료)의 반대
        boolean cycleInProgress = latestCycle.map(cycle -> !cycle.isEnded()).orElse(false);

        // 장부 예수금은 내림 — 인출 상한이라 반올림하면 표시액을 그대로 요청해도 거절될 수 있다(CapitalLedgerService 인출 거절 문장과 같은 절사). 행위 판정도 이 값을 쓴다
        return new StrategyDetail(strategy, initialDeposit, startDate, divisionCount, isReverseMode, currentRound, currentHoldings, vrSummary, dcaSummary, cycleInProgress,
                latestPosition.map(CyclePosition::deposit).map(currency::truncate).orElse(null),
                latestPosition.map(CyclePosition::avgPrice).orElse(null));
    }

    // 전략의 최초 사이클인지 — 최초 사이클만 첫 매매 개장 시각까지를 시작 전으로 본다(VrCycleStart)
    private static boolean isFirstCycle(StrategyCycle cycle, Optional<StrategyCycle> firstCycle) {
        return firstCycle.map(first -> first.id().equals(cycle.id())).orElse(false);
    }

}
