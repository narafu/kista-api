package com.kista.tradingcore.trading.application.service;

import org.jspecify.annotations.Nullable;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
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
import java.time.LocalDate;
import java.util.Objects;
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

    // VR 재설정 입력 — 상속·검증을 마친 새 버전 값(interval/band/recurring/ramp), 현재 사이클 V(시작 전 in-place 재스냅샷용), 램프 경과 주수
    // weeks: 시작 전 in-place 재스냅샷이 쓰는 현재 사이클 램프 주수 그대로 — 사이클 VR 상세에 함께 보관. 시작 후 재설정(새 버전만 발급)은 null
    record VrReconfiguration(UUID strategyId, UUID currentCycleId,
                             Integer intervalWeeks, BigDecimal bandWidth, Integer recurringAmount, VrRampParams ramp,
                             BigDecimal value, @Nullable Long weeks) {}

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

    // VR 운영 중 재설정 전용(시작 후): 새 버전(다음 version_no)/VR 상세만 발급 — 현재 사이클·포지션·주문은 그대로, 다음 롤오버가 활성 버전으로 새 사이클을 연다
    @Transactional
    void issueVrVersion(VrReconfiguration r) {
        issueNewVersion(r);
    }

    // VR 시작 전 재설정 전용: 현재 사이클이 아직 시작 전이라 새 사이클 없이 버전 교체 + 사이클 VR 상세(G·pool 상한) 재스냅샷(startDate·잔고·V 유지)
    // 현재 사이클이 최초 사이클이라는 보장은 없다 — 램프 weeks는 호출부가 현재 사이클에 보관된 값을 넘긴다
    @Transactional
    void reconfigureVrCycleBeforeStart(VrReconfiguration r) {
        // 시작 전 경로는 현재 사이클 램프 주수가 반드시 있어야 한다 — 시작 후 레코드(weeks=null)가 잘못 들어오면 여기서 막는다
        long weeks = Objects.requireNonNull(r.weeks(), "시작 전 재설정에는 램프 주수가 필요합니다.");
        StrategyVrDetail newDetail = issueNewVersion(r);
        UUID cycleId = r.currentCycleId();
        strategyCyclePort.updateStrategyVersion(cycleId, newDetail.strategyVersionId());
        // 사이클 VR 상세는 PK=cycleId upsert
        strategyCycleVrPort.save(new StrategyCycleVrDetail(cycleId, r.value(),
                newDetail.gradientAt(weeks), newDetail.poolLimitRateAt(weeks), weeks));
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
