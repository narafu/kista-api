package com.kista.tradingcore.trading.application.service.kind;

import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.trading.domain.creation.ResolvedCreation;
import com.kista.tradingcore.trading.domain.creation.StrategyCreationRequest;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.KindDetail;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;

import java.util.List;
import java.util.Map;
import java.util.UUID;

// 전략 종류별 차이를 모은 진입점 — 공통 서비스가 종류를 묻지 않도록 종류 패키지에 구현이 하나씩 있다
// 한 종류에만 있는 동작은 default(빈 구현·공통 규칙)로 두고 해당 종류만 재정의한다
public interface StrategyKind {

    StrategyType type();

    // 주문 계획 커널에 넘길 종류별 입력을 DB·시세에서 조립한다 (CycleOrderComputer가 호출)
    PlanInput loadPlanInput(PlanRequest request);

    // 등록 시 런타임 생성 정책 적용 — ticker는 모든 종류에서 생략 기본값·허용값·고정값 정책을 같게 적용한다
    default ResolvedCreation resolveCreation(StrategyCreationRequest request, StrategyCreationSettings settings) {
        StrategyTicker ticker = FieldRejectedException.attribute("ticker", () -> settings.ticker().resolve(request.ticker())); // 거절은 ticker에 귀속
        return resolveCreationFields(request, settings, ticker);
    }

    // 종류 고유 필드 해석 — 고유 설정이 없는 종류(PRIVACY·DCA)는 고정 분할 수만 적용한다
    default ResolvedCreation resolveCreationFields(StrategyCreationRequest request, StrategyCreationSettings settings,
                                                   StrategyTicker ticker) {
        return new ResolvedCreation(ticker, StrategyDefaults.DEFAULT_DIVISION_COUNT, null, null, null);
    }

    // 공통 저장 뒤 종류별 버전 상세·사이클 상세 저장 — 같은 트랜잭션(StrategyCreationPersister) 안에서 호출된다. 상세가 없는 종류는 빈 구현
    default void saveCreationDetail(CreationSaved saved, CreationDraft draft) {
    }

    // 조회 응답의 종류별 상세 — 같은 종류 전략 전체를 한 번에 읽는다(전략 수와 무관한 쿼리 수). 키는 strategyId, 없는 전략은 KindDetail.None으로 본다
    default Map<UUID, KindDetail> loadDetails(List<DetailRequest> requests) {
        return Map.of();
    }

    // 투자금 추가 뒤 종류별 후처리 — 최신 포지션·시작 금액 in-place 갱신 직후, 같은 트랜잭션(CapitalLedgerService.inject). 없으면 빈 구현
    default void afterCapitalInjected(CapitalAdjustment adjustment) {
    }

    // 투자금 인출의 종류별 검사·후처리 — 최신 포지션 in-place 갱신 직전, 같은 트랜잭션(CapitalLedgerService.withdraw)
    // 여기서 던지면 포지션·시작 금액은 고치지 않는다. 없으면 빈 구현
    default void beforeCapitalWithdrawn(CapitalAdjustment adjustment) {
    }
}
