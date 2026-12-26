package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import java.util.NoSuchElementException;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import com.kista.tradingcore.trading.domain.creation.VrRampValidator;
import com.kista.tradingcore.trading.domain.model.StrategyValidation;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.domain.model.ReconfigureVrCommand;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyAction;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// VR 전략 운영 중 재설정 — 램프·밴드·주기·적립금 파라미터 교체(새 버전 발급). 투자금 추가·인출은 capital-injection/withdrawal(CapitalLedgerService)이 현재 사이클 안에서 반영한다
// 시작 후: 새 버전만 발급하고 현재 사이클·주문은 그대로 둔다 — 다음 롤오버가 활성(최신) 버전으로 V′·G·pool 상한·적립금을 계산하고 새 사이클을 그 버전으로 연다(VrCycleRolloverService)
// 시작 전: 첫 사이클을 in-place로 새 버전에 붙이고 G·pool 상한 스냅샷을 다시 계산한다(V·잔고는 그대로)
// 램프 시계(경과 주수)는 사이클 ramp_weeks 기준 — 재설정해도 리셋하지 않는다(ramp_weeks가 없는 레거시 행만 최초 사이클 시작일 기준, VrCycleRolloverService와 동일 정책)
@Slf4j
@Service
@RequiredArgsConstructor
public class VrReconfigureService {

    private final StrategyPort strategyPort;
    private final AccountPort accountPort;
    private final StrategyCyclePort strategyCyclePort;
    private final StrategyVrDetailPort strategyVrDetailPort;
    private final StrategyCycleVrPort strategyCycleVrPort;
    private final CyclePositionPort cyclePositionPort;
    private final CycleSnapshotCreator cycleSnapshotCreator; // 버전 교체(+시작 전 사이클 in-place) 원자 저장
    private final ApplicationEventPublisher eventPublisher;   // stats 캐시 무효화
    private final MarketCalendarPort marketCalendarPort; // 주식 거래일 경계
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // VR 전략 파라미터 재설정 — 새 버전 발급. 시작 후에는 다음 롤오버부터, 시작 전에는 첫 사이클에 바로 반영
    // 투자금 추가·인출(CapitalLedgerService)·다른 재설정과 같은 사이클 행 잠금으로 직렬화한다 — 읽기·검증·저장을 모두 잠근 뒤에 해야 서로의 V·버전을 옛 값으로 되돌리지 않는다
    @Transactional
    public void reconfigure(UUID strategyId, UUID requesterId, ReconfigureVrCommand cmd) {
        Optional<UUID> lockedCycleId = strategyCyclePort.findLatestByStrategyId(strategyId).map(StrategyCycle::id);
        lockedCycleId.ifPresent(strategyCyclePort::lockForUpdate);
        Plan plan = plan(strategyId, requesterId, cmd);
        // 잠금을 기다리는 동안 롤오버가 새 사이클을 열었으면 잠그지 않은 사이클을 고치게 되므로 다시 시도하게 한다
        if (lockedCycleId.isPresent() && !lockedCycleId.get().equals(plan.reconfiguration().currentCycleId())) {
            throw new IllegalStateException("진행 중인 사이클이 방금 바뀌어 처리하지 못했습니다. 다시 시도하면 됩니다.");
        }
        if (plan.beforeStart()) {
            cycleSnapshotCreator.reconfigureVrCycleBeforeStart(plan.reconfiguration());
        } else {
            cycleSnapshotCreator.issueVrVersion(plan.reconfiguration());
        }
        // stats 캐시 무효화 — @EventListener라 동기 실행되며, 트랜잭션 동기화가 활성이면 afterCommit에 아니면 즉시 비운다
        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId));
        log.info("[strategyId={}] VR 재설정: beforeStart={}, interval={}, band={}, recurring={}", strategyId, plan.beforeStart(),
                plan.reconfiguration().intervalWeeks(), plan.reconfiguration().bandWidth(), plan.reconfiguration().recurringAmount());
    }

    // 재설정 검증 전용 — reconfigure와 같은 검사(plan)만 태우고 저장·이벤트는 없다
    // 소유권 실패는 재설정과 같은 403/404로 전파하고, 재설정이 400으로 거절하는 입력은 fieldErrors로 돌려준다
    public StrategyValidation validate(UUID strategyId, UUID requesterId, ReconfigureVrCommand cmd) {
        try { // 소유권 실패(SecurityException·NoSuchElementException)는 catch 대상이 아니라 그대로 전파된다
            CycleSnapshotCreator.VrReconfiguration r = plan(strategyId, requesterId, cmd).reconfiguration();
            BigDecimal requiredWithdrawal = r.recurringAmount() < 0
                    ? VrRampValidator.requiredWithdrawalAssets(r.recurringAmount(), r.intervalWeeks()) : null;
            return new StrategyValidation(List.of(), List.of(), new StrategyValidation.Derived(
                    null, null, RecurringMode.ofAmount(r.recurringAmount()), r.bandWidth(), r.intervalWeeks(),
                    r.ramp(), requiredWithdrawal, null, null, null, null));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return new StrategyValidation(List.of(StrategyValidation.FieldError.of(e)), List.of(), StrategyValidation.Derived.EMPTY);
        }
    }

    // 재설정 계획 — 소유권·종류·램프·인출식 최소자산·램프 시계까지. 쓰기·외부 호출 없음(reconfigure와 validate가 공유)
    private record Plan(OwnedStrategy owned, boolean beforeStart, CycleSnapshotCreator.VrReconfiguration reconfiguration) {}

    private Plan plan(UUID strategyId, UUID requesterId, ReconfigureVrCommand cmd) {
        OwnedStrategy owned = OwnedStrategy.load(strategyPort, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        strategy.requireNotArchived();
        if (!StrategyAction.RESET_VR.supports(strategy.type())) { // 지원 종류 SSOT — 응답 allowedActions 판정과 같은 기준
            throw new IllegalArgumentException("VR 전략만 재설정할 수 있습니다.");
        }

        StrategyCycle currentCycle = strategyCyclePort.requireLatestByStrategyId(strategyId);
        // 매매 시작 여부 — 시작 전이면 새 버전을 이 사이클에 바로 붙인다. 최초 사이클은 첫 매매 개장 시각까지 시작 전(VrCycleStart, 개장 pool과 같은 기준)
        LocalDate today = SessionTradeDates.nextTradeDate(ZonedDateTime.now(clock), marketCalendarPort);
        boolean beforeStart = !VrCycleStart.startedAt(currentCycle, () -> strategyCyclePort.findFirstByStrategyId(strategyId), marketCalendarPort,
                SessionTradeDates.tradeDateResolver(marketCalendarPort)).test(clock.instant());
        // 상속 기준은 활성(최신) 버전 — 시작 후 재설정을 연달아 하면 아직 롤오버 전인 앞선 변경값을 이어받아야 한다
        StrategyVrDetail currentDetail = strategyVrDetailPort.findActiveByStrategyId(strategyId)
                .orElseThrow(() -> new NoSuchElementException("VR 전략 버전 상세 없음: strategyId=" + strategyId));
        StrategyCycleVrDetail currentCycleVr = strategyCycleVrPort.findByCycleId(currentCycle.id())
                .orElseThrow(() -> new NoSuchElementException("VR 사이클 상세 없음: cycleId=" + currentCycle.id()));
        CyclePosition latestPosition = cyclePositionPort.findLatestOneByStrategyId(strategyId)
                .orElseThrow(() -> new NoSuchElementException("포지션 이력 없음: strategyId=" + strategyId));

        // 파라미터 상속 — 미지정 필드는 활성 버전 값 유지
        BigDecimal bandWidth = cmd.bandWidth() != null ? cmd.bandWidth() : currentDetail.bandWidth();
        int intervalWeeks = cmd.intervalWeeks() != null ? cmd.intervalWeeks() : currentDetail.intervalWeeks();
        int recurringAmount = cmd.recurringAmount() != null ? cmd.recurringAmount() : currentDetail.recurringAmount();

        VrRampParams ramp = cmd.vrRamp().inheritFrom(currentDetail);
        ramp.validate(intervalWeeks, bandWidth);

        // 인출식(recurringAmount<0) 최소자산 검증 — 등록 시점(VrRegistration)과 동일 규칙. 재설정은 잔고를 바꾸지 않으므로 현재 V + 장부 예수금으로 본다
        // 재설정은 override 개념이 없어 gate·required 양쪽에 같은 값을 넘긴다
        BigDecimal totalAssets = currentCycleVr.value().add(latestPosition.deposit());
        VrRampValidator.validateWithdrawalSufficiency(recurringAmount, intervalWeeks, totalAssets, totalAssets);

        // 램프 주수는 시작 전 in-place 재스냅샷만 쓴다 — 현재 사이클에 보관된 주수 그대로(재설정해도 리셋하지 않음, 사이클 시작일 불변).
        // 시작 후는 새 버전만 발급하고 사이클 VR 상세를 건드리지 않아(issueVrVersion) 램프 주수가 필요 없다 — 다음 롤오버가 사이클 ramp_weeks로 센다.
        // 램프 주수가 없는 사이클(컬럼 도입 전 이미지가 만든 행)만 최초 사이클 시작일부터 실제 경과 주수로 대신한다
        Long weeks = beforeStart
                ? currentCycleVr.rampWeeksOr(() -> StrategyVrDetail.rampWeeks(firstCycleStart(strategyId), today))
                : null;

        return new Plan(owned, beforeStart, new CycleSnapshotCreator.VrReconfiguration(
                strategyId, currentCycle.id(), intervalWeeks, bandWidth, recurringAmount, ramp,
                currentCycleVr.value(), weeks));
    }

    // 최초 사이클 시작일 — 램프 주수가 없는 레거시 사이클의 시작 전 재설정에서만 조회한다
    private LocalDate firstCycleStart(UUID strategyId) {
        return strategyCyclePort.findFirstByStrategyId(strategyId)
                .orElseThrow(() -> new NoSuchElementException("VR 최초 사이클이 없습니다: strategyId=" + strategyId))
                .startDate();
    }
}
