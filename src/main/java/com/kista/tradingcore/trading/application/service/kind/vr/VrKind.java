package com.kista.tradingcore.trading.application.service.kind.vr;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.VrInput;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import com.kista.tradingcore.trading.application.service.VrCycleStart;
import com.kista.tradingcore.trading.application.service.VrStrategyDetailService;
import com.kista.tradingcore.trading.application.service.kind.CapitalAdjustment;
import com.kista.tradingcore.trading.application.service.kind.CreationDraft;
import com.kista.tradingcore.trading.application.service.kind.CreationSaved;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import com.kista.tradingcore.trading.domain.creation.ResolvedCreation;
import com.kista.tradingcore.trading.domain.creation.StrategyCreationRequest;
import com.kista.tradingcore.trading.domain.creation.VrRampValidator;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.domain.model.VrOpeningPool;
import com.kista.tradingcore.trading.domain.model.VrValueAdjustment;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

// VR 종류 핸들러
@Component
@RequiredArgsConstructor
public class VrKind implements StrategyKind {

    private final StrategyCycleVrPort strategyCycleVrPort;    // VR 사이클 상세 (value·poolLimitRate)
    private final StrategyVrDetailPort strategyVrDetailPort;  // VR 전략 버전 상세 (bandWidth)
    private final OrderPort orderPort;                        // poolUsed 조회용
    private final CyclePositionPort cyclePositionPort;        // 개장 포지션
    private final CycleCapitalEventPort cycleCapitalEventPort; // 개장 pool 복원(개장 행에 들어간 현금 조정 되돌림)
    private final MarketCalendarPort marketCalendarPort;      // 개장 pool 시작 전 조정 판정(VrCycleStart)
    private final StrategyCyclePort strategyCyclePort;        // 최초 사이클 판정 — 최초 사이클만 첫 매매 개장 시각까지 시작 전
    private final VrStrategyDetailService vrStrategyDetailService; // 등록 시 버전·사이클 상세 저장

    @Override
    public StrategyType type() {
        return StrategyType.VR;
    }

    // 사이클·버전 상세를 DB에서 조회, 미존재 시 데이터 무결성 오류로 fail-fast
    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        StrategyCycle currentCycle = request.cycle();
        StrategyCycleVrDetail cycleVr = strategyCycleVrPort.findByCycleId(currentCycle.id())
                .orElseThrow(() -> new IllegalStateException("VR 사이클 상세가 없습니다."));
        StrategyVrDetail vrDetail = strategyVrDetailPort.findByStrategyVersionId(currentCycle.strategyVersionId())
                .orElseThrow(() -> new IllegalStateException("VR 전략 버전 상세가 없습니다."));
        BigDecimal poolUsed = orderPort.sumFilledBuyAmountByCycleId(currentCycle.id());
        // poolLimit(달러)은 개장 pool × 고정 poolLimitRate 스냅샷 — 시작 뒤 개장 행에 in-place로 들어간 현금 조정은 되돌린다(다음 롤오버부터 반영, 시작 전 조정은 바로 반영)
        CyclePosition openingPosition = cyclePositionPort.findFirstOne(currentCycle.id())
                .orElseThrow(() -> new IllegalStateException("VR 시작 포지션이 없습니다."));
        boolean firstCycle = strategyCyclePort.findFirstByStrategyId(currentCycle.strategyId())
                .map(first -> first.id().equals(currentCycle.id())).orElse(false);
        BigDecimal openingPool = VrOpeningPool.of(openingPosition,
                cycleCapitalEventPort.findByCycleIds(List.of(currentCycle.id())),
                VrCycleStart.startedAt(currentCycle, firstCycle, marketCalendarPort, SessionTradeDates.tradeDateResolver(marketCalendarPort)));
        BigDecimal poolLimit = StrategyVrDetail.poolLimitOf(openingPool, cycleVr.poolLimitRate());
        // referencePrice: bootstrap·일반 사다리 캡 판정 공용 기준가 — currentPrice 없으면(preview) 전일종가로 대체
        BigDecimal referencePrice = request.currentPrice() != null ? request.currentPrice() : request.prevClosePrice();
        return new VrInput(
                cycleVr.value(), vrDetail.bandWidth(), poolLimit, poolUsed, referencePrice, request.currentPrice(),
                vrDetail.recurringAmount());
    }

    @Override
    public ResolvedCreation resolveCreationFields(StrategyCreationRequest request, StrategyCreationSettings settings,
                                                  StrategyTicker ticker) {
        int recurringAmount = FieldRejectedException.attribute("recurringAmount", () -> resolveRecurringAmount(request, settings));
        BigDecimal bandWidth = FieldRejectedException.attribute("bandWidth", () -> settings.bandWidth().resolve(request.bandWidth()));
        Integer intervalWeeks = FieldRejectedException.attribute("intervalWeeks", () -> settings.intervalWeeks().resolve(request.intervalWeeks()));
        return new ResolvedCreation(ticker, StrategyDefaults.DEFAULT_DIVISION_COUNT, intervalWeeks, bandWidth, recurringAmount);
    }

    // 방향(recurringMode)만 설정으로 검증하고 recurringAmount의 실제 크기는 기존 VR 자산 규칙(VrRegistration)에 맡긴다.
    private static int resolveRecurringAmount(StrategyCreationRequest request, StrategyCreationSettings settings) {
        if (!settings.recurringMode().customizable()) {
            int amount = request.recurringAmount() != null ? request.recurringAmount() : 0;
            if (amount != 0) {
                throw new IllegalArgumentException("고정 입출금 방식에서는 정기 입출금액을 0으로만 지정할 수 있습니다.");
            }
            return 0;
        }
        if (request.recurringAmount() == null) {
            // 생략 시 설정된 기본 방향을 적용한다 — HOLD(=0)만 크기 없이 default 적용 가능하고,
            // 그 외 방향은 크기를 알 수 없어 명시 입력을 요구한다 (defaultValue는 방향만 의미, 금액은 의미하지 않음).
            RecurringMode defaultMode = settings.recurringMode().resolve(null);
            if (defaultMode != RecurringMode.HOLD) {
                throw new IllegalArgumentException("정기 입출금액을 입력해야 합니다.");
            }
            return 0;
        }
        settings.recurringMode().resolve(RecurringMode.ofAmount(request.recurringAmount()));
        return request.recurringAmount();
    }

    // 버전 상세(주기·밴드·적립액·램프) → 첫 사이클 상세(V·기울기·pool 한도율)
    @Override
    public void saveCreationDetail(CreationSaved saved, CreationDraft draft) {
        ResolvedCreation resolved = draft.resolved();
        StrategyVrDetail vrDetail = vrStrategyDetailService.saveVersionDetail(
                saved.version().id(), resolved.intervalWeeks(), resolved.bandWidth(), resolved.recurringAmount(), draft.ramp());
        vrStrategyDetailService.saveInitialCycleDetail(saved.cycle().id(), draft.vrValue(), vrDetail);
    }

    // VR 주식 추가 — 추가 주식은 현재 시장가치만큼 V에 더한다. 밴드 안 위치 유지(현금 추가는 V 그대로, 다음 롤오버 pool/G 항이 반영)
    @Override
    public void afterCapitalInjected(CapitalAdjustment adjustment) {
        if (adjustment.shares() <= 0) return;
        StrategyCycle cycle = adjustment.cycle();
        StrategyCycleVrDetail vr = requireCycleVr(cycle);
        // V=0인데 이미 보유 주식이 있으면(현금 시작 후 첫 롤오버 전) V는 0으로 둔다 — 추가분만 V로 잡으면 매도 사다리가 보유 전량을 헐값에 판다. 첫 롤오버가 평가금 기준으로 V를 정한다
        boolean bootstrapWithHoldings = vr.value().signum() == 0 && adjustment.before().holdings().signum() > 0;
        if (bootstrapWithHoldings) return;
        BigDecimal newValue = vr.value().add(BigDecimal.valueOf(adjustment.shares()).multiply(adjustment.currentPrice()))
                .setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
        strategyCycleVrPort.save(vr.withValue(newValue));
    }

    // VR 인출 — 주식 인출은 V × 남은/기존 수량(밴드 안 위치 유지, 음수 불가), 현금만은 V 그대로. 인출식은 인출 후 자산(V + 예수금)이 최소자산 이상이어야 한다
    @Override
    public void beforeCapitalWithdrawn(CapitalAdjustment adjustment) {
        StrategyCycle cycle = adjustment.cycle();
        int shares = adjustment.shares();
        StrategyCycleVrDetail vr = requireCycleVr(cycle);
        BigDecimal newValue = shares > 0
                ? VrValueAdjustment.afterShareWithdrawal(vr.value(), adjustment.before().wholeShares(), shares)
                : vr.value();
        // 인출식 최소자산은 다음 롤오버가 쓸 활성(최신) 버전 적립금·주기로 본다(재설정 때와 같은 규칙)
        UUID strategyId = adjustment.strategy().id();
        StrategyVrDetail active = strategyVrDetailPort.findActiveByStrategyId(strategyId)
                .orElseThrow(() -> new NoSuchElementException("VR 전략 버전 상세가 없습니다: strategyId=" + strategyId));
        BigDecimal totalAssets = newValue.add(adjustment.after().deposit());
        VrRampValidator.validateWithdrawalSufficiency(active.recurringAmount(), active.intervalWeeks(), totalAssets, totalAssets);
        if (shares > 0) {
            strategyCycleVrPort.save(vr.withValue(newValue));
        }
    }

    private StrategyCycleVrDetail requireCycleVr(StrategyCycle cycle) {
        return strategyCycleVrPort.findByCycleId(cycle.id())
                .orElseThrow(() -> new NoSuchElementException("VR 사이클 상세가 없습니다: cycleId=" + cycle.id()));
    }
}
