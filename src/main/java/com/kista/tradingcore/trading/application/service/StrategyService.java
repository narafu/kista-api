package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import java.util.NoSuchElementException;
import com.kista.shared.kernel.Currency;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.application.service.support.StrategyHistoryQueryService;

import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;

@Slf4j
@Service
@NamedInterface("api")
@RequiredArgsConstructor
@Transactional
public class StrategyService {

    private final StrategyStore strategyStore;
    private final StrategyCycleStore strategyCycleStore;
    private final CyclePositionStore cyclePositionStore;
    private final AccountPort accountPort;
    private final StrategyCreationService creationService;                 // 신규 전략 등록 전용
    private final StrategyDetailAssembler detailAssembler;                 // 응답 StrategyDetail 조립(조회·등록 공용)
    private final StrategyHistoryQueryService strategyHistoryQueryService; // 시드 미리보기 + 조회 2종
    private final CycleSnapshotCreator cycleSnapshotCreator;               // 재개 시 종료된 사이클 재오픈 전용
    private final OrderCancelService orderCancelService;                   // 일시중지·삭제 전 미체결 주문 정리
    private final ApplicationEventPublisher eventPublisher;                // stats 캐시 무효화 이벤트 발행
    private final StrategyStateWriter stateWriter;                         // 일시중지·삭제·보관 DB 쓰기 (취소 HTTP를 트랜잭션 밖에 두기 위해 분리)
    private final OrderStore orderStore;                                   // 보관 전 당일 접수 주문 확인
    private final TradingBatchRunStore batchRunStore;                      // 보관 전 당일 마감 리포트 반영 여부
    private final InfiniteMinSeedGuard minSeedGuard;                       // 시드 수정 시 INFINITE 최소 시드 검사
    private final StrategyUpdateWriter updateWriter;                       // update DB 쓰기 (전일종가 HTTP를 트랜잭션 밖에 두기 위해 분리)
    private final AccountBudgetLock budgetLock;                            // 시드 수정과 배치의 원장 판정~주문 저장 직렬화
    private final SplitGuard splitGuard;                                   // 주식분할 반영 전 재개 거절
    private final Clock clock;                                             // 당일(KST) 기준

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StrategyDetail register(UUID userId, UUID accountId, RegisterStrategyCommand cmd) {
        StrategyDetail detail = creationService.register(userId, accountId, cmd);
        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(userId)); // 신규 전략 등록 — stats 캐시 무효화
        return detail;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 증권사 주문 취소 HTTP 포함 — DB 쓰기는 StrategyStateWriter 짧은 트랜잭션
    public void delete(UUID strategyId, UUID requesterId) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Account account = owned.account();
        // 먼저 PAUSED로 기록해 이후 배치가 이 전략으로 새 주문을 만들지 않게 한 뒤 미체결 주문을 정리한다
        // 일시 장애로 증권사 취소에 실패한 주문이 있으면 삭제하지 않는다(삭제된 전략의 주문이 증권사에 남지 않도록) — 전략은 PAUSED로 남는다
        // 자격증명 오류(키 만료·철회)는 재시도로 풀리지 않아 삭제를 막지 않는다 — 그 주문은 PLACED로 남고 관리자에게 알린다
        stateWriter.pause(strategyId); // 보관 전략은 갱신 0건이어도 삭제는 진행한다
        CancelResult cancelled = orderCancelService.cancelOpenOrders(strategyId, account);
        if (cancelled.retryableFailedCount() > 0) {
            throw new IllegalStateException("증권사 주문 취소에 실패한 주문이 있어 전략을 삭제할 수 없습니다. 잠시 후 다시 시도하시기 바랍니다.");
        }
        stateWriter.delete(strategyId);
        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId)); // 삭제된 전략의 사이클이 통계에서 빠지므로 캐시 무효화
        log.info("[strategyId={}] 전략 삭제: requesterId={}, cancelledOrders={}", strategyId, requesterId, cancelled.cancelledCount());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 증권사 주문 취소 HTTP 포함 — DB 쓰기는 StrategyStateWriter 짧은 트랜잭션
    public void pause(UUID strategyId, UUID requesterId) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        Account account = owned.account();
        strategy.requireNotArchived(); // 보관 전략은 일시중지도 불가 (소유권 검증 이후 수행)
        // 중복 상태 guard — 이미 일시중지된 전략은 다시 일시중지 불가
        if (strategy.isPaused()) {
            throw new StrategyStatusConflictException("이미 일시중지된 전략입니다.");
        }
        // 먼저 PAUSED로 기록해 이후 배치가 새 주문을 만들지 않게 하고, 배치가 정지 뒤 체결을 기록하지 않으므로 오늘 미체결 주문을 정리한다
        // 취소 실패분은 관리자 알림 후 PLACED로 남는다
        if (!stateWriter.pause(strategyId)) { // 읽은 뒤 보관이 커밋된 경합
            throw new IllegalStateException("종료된 전략은 변경할 수 없습니다.");
        }
        CancelResult cancelled = orderCancelService.cancelOpenOrders(strategyId, account);
        log.info("[strategyId={}] 전략 일시중지: cancelledOrders={}, failedOrders={}",
                strategyId, cancelled.cancelledCount(), cancelled.failedCount());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 증권사 주문 취소 HTTP 포함 — DB 쓰기는 StrategyStateWriter 짧은 트랜잭션
    public void archive(UUID strategyId, UUID requesterId) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        Account account = owned.account();
        if (strategy.isArchived()) {
            throw new StrategyStatusConflictException("이미 종료된 전략입니다.");
        }
        // 보유 수량이 남은 전략은 보관 불가 — 보관 후엔 원장이 갱신되지 않으므로 포지션이 비어 있어야 한다(포지션 없음은 통과)
        boolean holdsShares = cyclePositionStore.findLatestOneByStrategyId(strategyId)
                .map(position -> position.holdings().signum() != 0)
                .orElse(false);
        if (holdsShares) {
            throw new IllegalStateException("보유 수량을 모두 매도한 뒤 종료할 수 있습니다.");
        }
        requireOrdersReported(strategyId, account);
        // PAUSED로 먼저 기록해 이후 배치가 새 주문을 만들지 않게 한 뒤 미체결 주문을 정리한다 — 취소 실패 시 PAUSED로 남는다
        stateWriter.pause(strategyId);
        CancelResult cancelled = orderCancelService.cancelOpenOrders(strategyId, account);
        if (cancelled.retryableFailedCount() > 0) {
            throw new IllegalStateException("증권사 주문 취소에 실패한 주문이 있어 종료할 수 없습니다. 잠시 후 다시 시도하시기 바랍니다.");
        }
        // 첫 점검과 PAUSED 기록 사이에 접수된 주문 재점검 — 마감 반영 전이면 PAUSED로 남기고 거부
        requireOrdersReported(strategyId, account);
        stateWriter.archive(strategyId);
        log.info("[strategyId={}] 전략 보관: cancelledOrders={}", strategyId, cancelled.cancelledCount());
    }

    // 접수 주문이 마감 리포트에 반영되기 전에 보관하면 체결이 원장에 남지 않는다 — OrderCancelService와 같이 오늘·다음 거래일(개장 배치 tradeDate) 둘 다 본다
    // 수동 보정 행(UNKNOWN_LEG)은 전략 주문이 아니라 제외, 끝난 사이클의 주문은 리포트가 집계하지 않아 제외(CloseReportScope와 같은 기준)
    private void requireOrdersReported(UUID strategyId, Account account) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        if (batchRunStore.hasUnreportedBefore(now.withZoneSameInstant(TimeZones.KST).toLocalDate(), strategyId)) {
            throw new IllegalStateException("지난 거래일에 접수된 주문이 마감 반영된 뒤 종료할 수 있습니다.");
        }
        for (LocalDate date : SessionTradeDates.tradeDateCandidates(now)) {
            boolean hasPlaced = orderStore.findCurrentLedgerOrders(strategyId, date).stream()
                    .anyMatch(Order::isBrokerSubmitted);
            if (hasPlaced && !batchRunStore.isReported(date, strategyId)) {
                throw new IllegalStateException("오늘 접수된 주문이 마감 반영된 뒤 종료할 수 있습니다.");
            }
        }
    }

    public void resume(UUID strategyId, UUID requesterId) {
        Strategy strategy = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId).strategy();
        strategy.requireNotArchived(); // 보관은 한 방향 — 재개 불가
        // 중복 상태 guard — 이미 활성화된 전략은 재활성화 불가 (소유권 검증 이후 수행)
        if (strategy.isActive()) {
            throw new StrategyStatusConflictException("이미 활성화된 전략입니다.");
        }
        // 최신 사이클 행을 잠근 뒤 분할 반영 대기를 본다 — 분할 환산도 같은 행을 잠근다. 잠금은 이 트랜잭션(클래스 @Transactional) 커밋까지 유지된다
        strategyCycleStore.findLatestByStrategyId(strategyId).ifPresent(seen -> strategyCycleStore.lockForUpdate(seen.id()));
        splitGuard.requireNoPending(strategy); // 분할 전 종가로 하는 1주 미만 판정보다 먼저
        reopenCycleIfEnded(strategy, requesterId);
        if (!strategyStore.updateStatusUnlessArchived(strategyId, StrategyStatus.ACTIVE)) { // 읽은 뒤 보관이 커밋된 경합 — 스냅샷 save로 덮어쓰지 않는다
            throw new IllegalStateException("종료된 전략은 변경할 수 없습니다.");
        }
        log.info("[strategyId={}] 전략 재개", strategyId);
    }

    // 자동 시작이 꺼진 전략은 청산 시 자동 rotation 없이 사이클이 종료된 채로 PAUSED된다(CycleRotationService).
    // 그 상태에서 status만 ACTIVE로 되돌리면 종료된 사이클(endDate 있음)이 여전히 "최신 사이클"로 남아
    // BatchContextFactory가 매 배치마다 좀비 사이클로 판정해 skip — 재개가 실제로는 매매를 재개시키지 못한다.
    // 재개 시점에 종료 원장에 재투자 비율을 적용한 투자금(nextSeed)으로 새 사이클을 열어 이를 방지한다.
    private void reopenCycleIfEnded(Strategy strategy, UUID requesterId) {
        // VR은 endsCycleOnLiquidation()=false라 이 경로로 종료되지 않는다(항상 rollover/재설정이 원자적으로
        // 대체 사이클을 만든다) — 그 불변식이 깨졌을 때 여기서 VR 상세(strategy_cycle.vr_*) 없는 사이클을
        // 만들어버리는 사고를 막기 위해 명시적으로 제외한다
        if (strategy.isVr()) return;
        // resume이 최신 사이클 행을 잠근 뒤 종료 여부를 다시 읽는다 — 동시 재개와 무한매수 전량 인출(FullWithdrawalCycleRestarter)이 새 사이클을 이미 열었으면 건너뛴다
        // (잠그지 않으면 둘째가 uq_strategy_cycle_open에 막힌다). 진행 중으로 보여도 잠근다 — 잠그지 않으면 전량 인출이 막 끝낸 사이클을 놓쳐
        // ACTIVE에 끝난 사이클만 남는다
        StrategyCycle latestCycle = strategyCycleStore.findLatestByStrategyId(strategy.id()).orElse(null);
        if (latestCycle == null || !latestCycle.isEnded()) return;
        StrategyVersion activeVersion = strategyStore.findActiveVersion(strategy.id())
                .orElseThrow(() -> new NoSuchElementException("활성 전략 버전이 없습니다: " + strategy.id()));
        BigDecimal closingPrice = cyclePositionStore.findLatestOneByStrategyId(strategy.id())
                .map(CyclePosition::closingPrice)
                .orElse(null);
        // rotation(CycleRotationService)과 같은 재투자 비율 규칙 — 손실은 종료 원장 전부, 수익은 비율만큼(비율 밖은 미배정 현금). 자동 시작이 꺼진 전략도 저장된 비율을 쓴다
        BigDecimal seed = latestCycle.nextSeed(strategy.cycleRestart(), latestCycle.endAmount());
        // 1주도 못 사는 투자금으로 재개하면 0회차 매수가 원장 상한에 막혀 교착 — 거부
        if (closingPrice != null && seed.compareTo(closingPrice) < 0) {
            // 종료 원장으로는 1주를 살 수 있으면 재투자 비율 때문에 부족한 것이라 삭제하지 않고 비율만 충분히 올리면 된다
            if (latestCycle.endAmount().compareTo(closingPrice) >= 0) {
                // 1주 가격(USD)과 비교하는 투자금이라 둘 다 USD 표기(Currency.display)
                throw new IllegalStateException(
                        "다음 사이클 투자금(%s)이 1주 가격(%s)보다 작아 재개할 수 없습니다. 수익 재투자 비율을 충분히 올리면 재개할 수 있습니다."
                                .formatted(Currency.USD.display(seed), Currency.USD.display(closingPrice)));
            }
            throw new IllegalStateException(
                    "다음 사이클 투자금(%s)이 1주 가격(%s)보다 작아 재개할 수 없습니다. 전략을 삭제한 뒤 충분한 투자금으로 다시 등록해야 합니다."
                            .formatted(Currency.USD.display(seed), Currency.USD.display(closingPrice)));
        }
        cycleSnapshotCreator.createCycleAndSnapshot(strategy.id(), activeVersion.id(), seed, closingPrice);
        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId)); // 새 사이클 생성 — stats 캐시 무효화
        log.info("[strategyId={}] 재개 — 종료된 사이클 재오픈: seed={}, cycleAutoStart={}, cycleReinvestPercent={}",
                strategy.id(), seed, strategy.cycleRestart().autoStart(), strategy.cycleRestart().reinvestPercent());
    }

    // 관리자 일시중지/재개 사전 검증 — 계좌·전략 조회, 소속 검사, 보관 변경 거부. 실행할 소유자 userId를 돌려주고, 이미 같은 상태면 empty(no-op)
    // pause/resume을 여기서 부르면 self-invocation이라 각자의 트랜잭션 경계(pause는 NOT_SUPPORTED)가 사라져 호출자가 프록시로 직접 부른다
    @Transactional(readOnly = true)
    public Optional<UUID> adminStatusChangeOwner(UUID accountId, UUID strategyId, StrategyStatus target) {
        Account account = accountPort.findByIdOrThrow(accountId);
        Strategy strategy = strategyStore.findByIdOrThrow(strategyId);
        if (!strategy.accountId().equals(account.id())) {
            throw new IllegalArgumentException("전략이 해당 계좌에 속하지 않습니다.");
        }
        if (target == StrategyStatus.ARCHIVED) {
            throw new IllegalArgumentException("종료 상태로는 변경할 수 없습니다."); // 종료는 사용자 종료 API 전용
        }
        if (strategy.status() == target) return Optional.empty(); // 이미 같은 상태 — 기존 동작대로 no-op
        return Optional.of(account.userId());
    }

    // 로그인 사용자의 전 계좌 전략 목록 (계좌 무관 집계) — 모바일 전략 탭용
    @Transactional(readOnly = true)
    public List<StrategyDetail> listByUserId(UUID userId, boolean includeArchived) {
        List<Account> accounts = accountPort.findByUserId(userId);
        List<UUID> accountIds = accounts.stream().map(Account::id).toList();
        Map<UUID, Currency> currencyByAccountId = accounts.stream()
                .collect(Collectors.toMap(Account::id, a -> a.broker().getCurrency())); // 이미 조회한 계좌에서 통화 맵 구성
        Map<UUID, List<Strategy>> strategiesByAccount = strategyStore.findByAccountIds(accountIds);
        List<Strategy> strategies = accountIds.stream()
                .flatMap(id -> strategiesByAccount.getOrDefault(id, List.of()).stream())
                .filter(s -> includeArchived || !s.isArchived()) // 보관 전략은 요청 시에만 포함
                .toList();
        return detailAssembler.toDetails(strategies, currencyByAccountId);
    }

    @Transactional(readOnly = true)
    public List<StrategyDetail> listByAccountId(UUID accountId, UUID requesterId) {
        Account account = accountPort.requireOwnedAccount(accountId, requesterId);
        return detailAssembler.toDetails(strategyStore.findByAccountId(accountId).stream().filter(s -> !s.isArchived()).toList(), Map.of(accountId, account.broker().getCurrency()));
    }

    @Transactional(readOnly = true)
    public StrategyDetail getById(UUID strategyId, UUID requesterId) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        Account account = owned.account();
        return detailAssembler.toDetail(strategy, account.broker().getCurrency());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // INFINITE 최소 시드 검사의 전일종가 HTTP는 트랜잭션 밖 — 소유권·잠금·쓰기는 StrategyUpdateWriter 트랜잭션
    public StrategyDetail update(UUID strategyId, UUID requesterId, UpdateStrategyCommand cmd) {
        BigDecimal minSeed = updateMinSeed(strategyId, requesterId, cmd);
        if (cmd.newSeed() == null) return updateWriter.update(strategyId, requesterId, cmd, minSeed);
        // 시드 수정은 배치의 원장 판정~주문 저장과 겹치지 않게 인출과 같은 계좌 락을 잡는다
        UUID accountId = strategyStore.findByIdOrThrow(strategyId).accountId();
        return budgetLock.callForRequest(accountId, () -> updateWriter.update(strategyId, requesterId, cmd, minSeed));
    }

    // 등록 검증 — 저장·이벤트 없이 등록과 같은 해석·검증 경로만 태운다
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 시세 HTTP 포함 — register와 같은 이유
    public StrategyValidation validateRegistration(UUID userId, UUID accountId, RegisterStrategyCommand cmd) {
        return creationService.validate(userId, accountId, cmd);
    }

    // 수정 검증 — update와 같은 사전 검사(updateMinSeed)와 StrategyUpdateWriter 검사를 쓰기 없이 태운다. 소유권 실패는 update와 같은 403/404
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 최소 시드 전일종가 HTTP는 트랜잭션 밖 — 검사는 writer의 읽기 전용 트랜잭션
    public StrategyValidation validateUpdate(UUID strategyId, UUID requesterId, UpdateStrategyCommand cmd) {
        BigDecimal minSeed = null;
        List<StrategyValidation.FieldError> fieldErrors = List.of();
        try {
            minSeed = updateMinSeed(strategyId, requesterId, cmd);
            updateWriter.validate(strategyId, requesterId, cmd, minSeed);
        } catch (IllegalArgumentException | IllegalStateException e) {
            fieldErrors = List.of(StrategyValidation.FieldError.of(e));
        }
        if (cmd.newSeed() == null) {
            return new StrategyValidation(fieldErrors, List.of(), StrategyValidation.Derived.EMPTY);
        }
        // 시드 수정 — 등록 검증과 같은 시드 미리보기로 기준가·가용 예수금·PRIVACY 최소 시드·기준표 없음을 채운다(시세 실패는 fail-open)
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        // 가용 예수금은 이 전략 자신의 원장을 빼지 않는다(그 시드로 쓸 수 있는 최대 현금)
        // 분할 수 0: INFINITE 최소 시드는 위 updateMinSeed(활성 버전 분할 수)를 쓰고, 다른 타입의 최소 시드 계산은 분할 수를 쓰지 않는다
        StrategySeedPreview preview = BrokerCallGuard.tryGet("수정 검증용 시드 미리보기: strategyId=" + strategyId,
                        () -> strategyHistoryQueryService.strategySeedPreview(owned.account(), strategy.type(), strategy.ticker(), 0, strategy.id()))
                .orElse(null);
        StrategyValidation.Derived derived = new StrategyValidation.Derived(
                null, null, null, null, null, null, null,
                preview != null ? preview.basePrice() : null,
                strategy.isInfinite() || preview == null ? minSeed : preview.minSeed(),
                preview != null ? preview.skipReason() : null,
                preview != null ? preview.availableCash() : null);
        List<StrategyValidation.Warning> warnings = preview != null
                ? StrategyValidation.depositWarnings(cmd.newSeed(), preview.availableCash(), owned.currency()) : List.of();
        return new StrategyValidation(fieldErrors, warnings, derived);
    }

    // INFINITE 시드 수정의 최소 시드 — HTTP 전에 싼 입력 검증부터(무효 시드로 시세 조회를 낭비하지 않는다), 조회 실패는 null(검사 건너뜀)
    private BigDecimal updateMinSeed(UUID strategyId, UUID requesterId, UpdateStrategyCommand cmd) {
        if (cmd.newSeed() == null) return null;
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        if (!owned.strategy().isInfinite()) return null;
        FieldRejectedException.attribute("initialDeposit", () -> StrategyUpdateWriter.requireValidSeed(cmd.newSeed(), owned.currency()));
        return minSeedGuard.minSeed(owned.strategy());
    }

    // ── 조회 전용 (stats에서 이관 — 전략 소유 read) ─────────────────────────────

    // 전략 등록/수정 폼용 최소시드·기준가 미리보기 (등록 시점 minRequiredDeposit 계산과 동일 경로)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StrategySeedPreview strategySeedPreview(
            UUID accountId, UUID requesterId,
            StrategyType type, StrategyTicker ticker, int divisionCount) {
        return strategyHistoryQueryService.strategySeedPreview(accountId, requesterId, type, ticker, divisionCount);
    }

    // 전략(사이클) 기준 거래 이력 조회 — 커서 기반 페이지네이션
    @Transactional(readOnly = true)
    public CursorPage<CycleHistoryView> getByStrategy(UUID strategyId, UUID requesterId,
                                          LocalDate from, LocalDate to, PageQuery page) {
        return strategyHistoryQueryService.getByStrategy(strategyId, requesterId, from, to, page);
    }

    // 전략(사이클) 기준 기간 내 주문 내역 조회 — 사용자 전략 상세 화면용
    @Transactional(readOnly = true)
    public CursorPage<StrategyOrderView> getOrdersByStrategy(UUID strategyId, UUID requesterId, StrategyOrderFilter filter, PageQuery page) {
        return strategyHistoryQueryService.getOrdersByStrategy(strategyId, requesterId, filter, page);
    }

}
