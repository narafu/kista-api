package com.kista.tradingcore.trading.application.port.output;

import java.util.NoSuchElementException;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface StrategyCyclePort {
    StrategyCycle save(StrategyCycle cycle);

    // 사이클 단위 동시 실행 직렬화 — 현재 트랜잭션 종료(커밋/롤백)까지 row lock 보유
    void lockForUpdate(UUID cycleId);

    // 전략의 현재 사이클 — deleted_at IS NULL 중 createdAt 최신 1건
    Optional<StrategyCycle> findLatestByStrategyId(UUID strategyId);

    // 전략의 현재 활성 사이클 조회, 없으면 NoSuchElementException(404, ProblemDetailExceptionHandler) — 구 CycleLookups.requireLatestCycle
    default StrategyCycle requireLatestByStrategyId(UUID strategyId) {
        return findLatestByStrategyId(strategyId)
                .orElseThrow(() -> new NoSuchElementException("활성 사이클 없음: strategyId=" + strategyId));
    }

    // 전략의 최초 사이클 — VR 첫 등록 bootstrap 판정에 사용
    Optional<StrategyCycle> findFirstByStrategyId(UUID strategyId);

    // 여러 전략의 전체 사이클 배치 조회 (통계용) — deleted 제외, createdAt 오름차순
    List<StrategyCycle> findByStrategyIds(Collection<UUID> strategyIds);

    // 사용자 사이클 성과 목록 keyset 페이지 (created_at DESC, id DESC) — 본인 계좌의 비삭제 전략·사이클만, 필터 AND 적용
    List<StrategyCycle> findPageByUser(StrategyCyclePageQuery query);

    // 여러 전략의 현재 사이클 배치 조회 (목록 조회 N+1 방지) — strategyId 기준 최신 1건씩
    Map<UUID, StrategyCycle> findLatestByStrategyIds(Collection<UUID> strategyIds);

    // 사이클 종료 기록 — holdings=0 청산 시 종료금액·종료일자 저장
    void markEnded(UUID cycleId, BigDecimal endAmount, LocalDate endDate);

    // 투자금 추가·인출 — 사이클 시작금액(startAmount)만 갱신, 개장 평가는 이력 합계로 통계가 더한다
    void updateStartAmount(UUID cycleId, BigDecimal startAmount);

    // 시작 전 VR 재설정 — 사이클의 전략 버전 교체(새 버전 FK)
    void updateStrategyVersion(UUID cycleId, UUID strategyVersionId);

    // 전략 삭제 시 사이클 일괄 소프트 삭제
    void deleteByStrategyId(UUID strategyId);

    // 계좌·사용자 삭제 cascade 용 (전략 삭제와 함께 수행)
    void deleteByAccountId(UUID accountId);
    void deleteByUserId(UUID userId);
}
