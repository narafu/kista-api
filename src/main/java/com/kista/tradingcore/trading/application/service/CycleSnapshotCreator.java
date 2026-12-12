package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVersionPort;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// 사이클 재등록 시 StrategyCycle + 초기 CyclePosition 스냅샷을 원자적으로 저장
// CycleRotationService에서 @Transactional self-invocation 우회를 위해 분리
// package-private — application/service 패키지 전용
@Service
@RequiredArgsConstructor
class CycleSnapshotCreator {

    private final StrategyCyclePort strategyCyclePort;
    private final CyclePositionPort cyclePositionPort;
    private final StrategyCycleVrPort strategyCycleVrPort; // VR 사이클 상세 저장
    private final StrategyVersionPort strategyVersionPort; // VR 재설정 시 버전 교체
    private final VrStrategyDetailService vrStrategyDetailService;  // VR 재설정 시 새 버전 상세 저장
    private final CycleCapitalEventPort cycleCapitalEventPort; // VR 시작 전 재설정 원장 차액 이력
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 새 StrategyCycle + 시작 스냅샷을 하나의 트랜잭션으로 저장 — 중간 실패 시 고아 사이클 방지
    @Transactional
    StrategyCycle createCycleAndSnapshot(UUID strategyId, UUID versionId, BigDecimal seed, BigDecimal price) {
        // 보유 0으로 여는 사이클이라 개장 평가 = 시드
        StrategyCycle newCycle = strategyCyclePort.save(StrategyCycle.start(strategyId, versionId, seed, seed, LocalDate.now(clock)));
        cyclePositionPort.save(CyclePosition.cycleStartSnapshot(newCycle.id(), seed, price));
        return newCycle;
    }

    // VR 새 사이클 생성 입력 — 같은 타입 인자(BigDecimal 3·UUID 2)의 자리 바뀜을 막으려고 묶는다
    // rampWeeks: 새 사이클의 일정상 램프 경과 주수 — gradient·poolLimitRate를 계산한 그 주수를 사이클에 함께 보관한다
    record VrCycleStart(UUID strategyId, UUID strategyVersionId, AccountBalance postBalance, BigDecimal closingPrice,
                        BigDecimal newValue, int gradient, BigDecimal poolLimitRate, long rampWeeks, LocalDate startDate) {}

    // VR 재설정 입력 — 상속·검증을 마친 새 버전 값(interval/band/recurring/ramp)과 자본 조정 후 잔고
    // weeks: 재설정 후 사이클의 램프 경과 주수(새 사이클이면 그 시작 시점, 시작 전 in-place면 현재 사이클 값 그대로) — 사이클 VR 상세에 함께 보관
    record VrReconfiguration(UUID strategyId, UUID currentCycleId,
                             Integer intervalWeeks, BigDecimal bandWidth, Integer recurringAmount, VrRampParams ramp,
                             AccountBalance postBalance, BigDecimal closingPrice, BigDecimal newValue, long weeks) {}

    // VR N주 롤오버 전용: StrategyCycle + holdings 승계 스냅샷 + VR 사이클 상세를 원자적으로 저장
    // holdings 승계: 이전 사이클의 보유량·평단가·예수금을 새 사이클 첫 스냅샷으로 이어받음
    // startDate: 배치가 실제로 도는 날(종가 누락 재시도로 며칠 밀릴 수 있음)이 아닌 evaluationDate(롤오버일 = due일 이전 마지막 거래일) —
    // 밀린 실행일을 새 기준일로 삼으면 다음 due일도 함께 밀려 N주 스케줄이 매번 누적 drift된다 (VrCycleRolloverService.rollIfDue 참고)
    @Transactional
    StrategyCycle createVrCycleAndSnapshot(VrCycleStart start) {
        // 새 사이클 생성 — 시드(startAmount)는 롤오버 후 예수금과 보유 주식 평가액의 합계
        BigDecimal startAmount = totalAssets(start.postBalance(), start.closingPrice());
        StrategyCycle newCycle = strategyCyclePort.save(
                StrategyCycle.start(start.strategyId(), start.strategyVersionId(), startAmount, startAmount, start.startDate())); // 개장 평가 = 시작 금액(종가 평가)
        // holdings 승계 스냅샷: 이전 사이클 보유량·평단가·예수금·종가 그대로 기록
        cyclePositionPort.save(CyclePosition.tradeSnapshot(newCycle.id(), start.postBalance(), start.closingPrice()));
        // VR 사이클 상세 저장 — V′·gradient·poolLimitRate·램프 주수 스냅샷
        strategyCycleVrPort.save(new StrategyCycleVrDetail(newCycle.id(), start.newValue(), start.gradient(), start.poolLimitRate(),
                start.rampWeeks()));
        return newCycle;
    }

    // VR 롤오버 전용: 옛 사이클 종료(markEnded)와 새 사이클/스냅샷/VR 상세 생성을 하나의 트랜잭션으로 처리
    // 두 단계가 별도 트랜잭션이면 새 사이클 생성 실패 시 ACTIVE VR 전략에 종료된 사이클만 남는다(재개로도 복구 불가) — VrCycleRolloverService.rollIfDue에서 호출
    @Transactional
    StrategyCycle rolloverVrCycle(UUID endedCycleId, BigDecimal endAmount, LocalDate endDate, VrCycleStart start) {
        strategyCyclePort.markEnded(endedCycleId, endAmount, endDate);
        return createVrCycleAndSnapshot(start);
    }

    // VR 운영 중 재설정 전용(시작 후): 신규 버전(다음 version_no)/VR상세 저장 + 기존 사이클 종료 + 새 사이클/스냅샷 생성을 하나의 트랜잭션으로 처리
    // 중간 실패 시 "활성 버전 없음" 또는 "사이클 종료됐지만 신규 사이클 없음" 등 고아 상태 방지 — VrReconfigureService에서 호출
    @Transactional
    StrategyCycle reconfigureVrCycle(VrReconfiguration r) {
        StrategyVrDetail newDetail = issueNewVersion(r);
        // 현재 사이클은 자본 조정 전 포지션을 종가로 평가해 종료한다.
        AccountBalance preAdjustmentBalance = cyclePositionPort.findLatestOne(r.currentCycleId())
                .orElseThrow(() -> new IllegalStateException("VR 재설정 전 포지션이 없습니다."))
                .toBalance();
        // 옛 사이클 종료일 = 새 사이클 시작일 = 오늘(KST) — 다음 거래일(nextTradeDate)을 쓰면 04:30 이후 하루 겹쳐 stats 연속성 판정이 깨진다.
        // 새 시작일을 nextTradeDate로 두면 배치 hasStartedBy가 그날 밤 매매를 건너뛰므로 오늘로 통일한다
        LocalDate cycleDate = LocalDate.now(clock);
        strategyCyclePort.markEnded(r.currentCycleId(), totalAssets(preAdjustmentBalance, r.closingPrice()), cycleDate);
        // 새 사이클 + holdings 승계 스냅샷 원자 생성 — 램프 시계(weeks) 기준 gradient/poolLimitRate 재계산 스냅샷
        return createVrCycleAndSnapshot(new VrCycleStart(r.strategyId(), newDetail.strategyVersionId(), r.postBalance(), r.closingPrice(),
                r.newValue(), newDetail.gradientAt(r.weeks()), newDetail.poolLimitRateAt(r.weeks()), r.weeks(), cycleDate));
    }

    // VR 시작 전 재설정 전용: 현재 사이클이 아직 시작 전이라 새 사이클 없이 in-place 갱신(버전 교체·startAmount·포지션·사이클 VR 상세, startDate 유지)
    // 현재 사이클이 최초 사이클이라는 보장은 없다 — 램프 weeks는 호출부가 현재 사이클에 보관된 값을 넘긴다
    @Transactional
    void reconfigureVrCycleBeforeStart(VrReconfiguration r) {
        StrategyVrDetail newDetail = issueNewVersion(r);
        UUID cycleId = r.currentCycleId();
        strategyCyclePort.updateStrategyVersion(cycleId, newDetail.strategyVersionId());
        // 시작 금액만 새 자본으로 갱신 — openAmount(개장 평가)는 개장 시 1회만 기록하고 이후 변경은 RESET 이력으로 남긴다(첫 행 종가는 갱신하지 않으므로 r.closingPrice 기준)
        strategyCyclePort.updateStartAmount(cycleId, totalAssets(r.postBalance(), r.closingPrice()));
        // holdings·평단도 바뀌므로 updateBalance — CapitalLedgerService와 같은 in-place 방식
        CyclePosition latest = cyclePositionPort.findLatestOne(cycleId)
                .orElseThrow(() -> new IllegalStateException("VR 재설정 전 포지션이 없습니다."));
        // 포지션의 closingPrice는 의도적으로 그대로 둔다(CapitalLedgerService와 동일) — 현재가 평가는 startAmount가 담는다
        cyclePositionPort.updateBalance(latest.id(), r.postBalance());
        recordResetEvent(cycleId, latest, r.postBalance());
        // 사이클 VR 상세는 PK=cycleId upsert
        strategyCycleVrPort.save(new StrategyCycleVrDetail(cycleId, r.newValue(),
                newDetail.gradientAt(r.weeks()), newDetail.poolLimitRateAt(r.weeks()), r.weeks()));
    }

    // 재설정의 원장 차액을 RESET 이력으로 기록 — 원금 차액은 원가 기준(주식 추가는 입력 단가, 인출은 평단; VrReconfigureService.applyCapitalAdjustment와 같은 기준), 변화가 없으면 생략
    private void recordResetEvent(UUID cycleId, CyclePosition latest, AccountBalance post) {
        AccountBalance old = latest.toBalance();
        BigDecimal depositDelta = post.deposit().subtract(old.deposit());
        BigDecimal holdingsDelta = post.holdings().subtract(old.holdings());
        if (depositDelta.signum() == 0 && holdingsDelta.signum() == 0) return;
        BigDecimal principalDelta = bookValue(post).subtract(bookValue(old))
                .setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
        cycleCapitalEventPort.save(new CycleCapitalEvent(null, cycleId, latest.id(), CycleCapitalEvent.Kind.RESET,
                depositDelta, holdingsDelta, principalDelta, Instant.now(clock)));
    }

    // 장부가 = 예수금 + 보유수량 × 평단(없으면 0)
    private static BigDecimal bookValue(AccountBalance b) {
        BigDecimal cost = b.avgPrice() != null ? b.avgPrice().multiply(b.holdings()) : BigDecimal.ZERO;
        return b.deposit().add(cost);
    }

    // 다음 version_no로 새 버전 + VR 버전 상세 발급(현재 버전은 최대 version_no, 옛 버전은 이력으로 남김) (두 재설정 경로 공용)
    private StrategyVrDetail issueNewVersion(VrReconfiguration r) {
        UUID strategyId = r.strategyId();
        int nextVersionNo = strategyVersionPort.nextVersionNo(strategyId);
        // 새 버전 발급 — version_no 최대가 현재 버전이 된다 (버전 이력은 계속 누적)
        StrategyVersion newVersion = strategyVersionPort.save(
                new StrategyVersion(null, strategyId, nextVersionNo, null));
        // 새 램프 파라미터로 VR 버전 상세 저장
        return vrStrategyDetailService.saveVersionDetail(
                newVersion.id(), r.intervalWeeks(), r.bandWidth(), r.recurringAmount(), r.ramp());
    }

    private static BigDecimal totalAssets(AccountBalance balance, BigDecimal closingPrice) {
        return balance.deposit()
                .add(closingPrice.multiply(balance.holdings()))
                .setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
    }
}
