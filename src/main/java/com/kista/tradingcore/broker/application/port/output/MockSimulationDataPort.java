package com.kista.tradingcore.broker.application.port.output;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.domain.model.PlacedOrderView;
import com.kista.tradingcore.broker.domain.model.PositionView;
import com.kista.tradingcore.broker.domain.model.StrategyRefLite;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

// MockBrokerAdapter 전용 — 실제 증권사 API 없이 trading이 소유한 영속 데이터(주문·사이클·포지션)를 조회하기 위한 broker 소유 포트.
// 데이터를 필요로 하는 쪽(broker)이 포트를 정의하고 데이터를 가진 쪽(trading)이 구현한다. 반환 타입도 broker 소유 얇은 뷰 레코드(Order/CyclePosition 전체가 아닌
// MockBrokerAdapter가 실제로 읽는 필드만)로 제한한다.
@NamedInterface("api")
public interface MockSimulationDataPort {

    // 계좌·종목의 그 거래일 접수 주문(취소 제외) — 실제 증권사처럼 전략 상태·사이클과 무관하게 돌려준다(체결 시뮬레이션 대상)
    List<PlacedOrderView> findSubmittedOrders(UUID accountId, StrategyTicker ticker, LocalDate tradeDate);

    // 전략 기준 최신 포지션 스냅샷 (없으면 empty — 아직 체결 이력 없음)
    Optional<PositionView> findLatestPosition(UUID strategyId);

    // 계좌에 속한 전략 목록(id+ticker만, 보관 제외 — 원장 합계와 같은 기준) — MockBrokerAdapter가 계좌+ticker로 전략을 해석할 때 사용
    List<StrategyRefLite> findStrategiesByAccountId(UUID accountId);
}
