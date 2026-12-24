package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.Collectors;

// 전략 목록 → BatchContext 목록 변환 — 조회 실패한 전략은 skip + notifyError
@Slf4j
@Component
@ConditionalOnWorkerRole // 소비자(개장·마감 스케줄러)가 worker 전용 — web role에선 등록하지 않는다
@RequiredArgsConstructor
class BatchContextFactory {

    private final AccountPort accountPort;
    private final StrategyCycleStore strategyCycleStore;
    private final TradingUserProfilePort tradingUserProfilePort;
    private final TradingErrorReportPort errorReportPort; // 조회 실패 관리자 알림 (출력 포트 경유 — application.event/service 미직접의존)

    // 전략별 현재 사이클·계좌·사용자 조회 — 조회 실패한 전략은 skip + notifyError
    List<BatchContext> buildAll(List<Strategy> strategies) {
        // 계좌·사용자·사이클은 전략 수만큼 개별 조회하지 않고 배치로 1회씩 조회해 N+1 제거
        // Account 애그리게이트는 여기서 TradingAccount 투영으로 변환 — 배치 경로에는 투영만 흐른다
        Map<UUID, TradingAccount> accountsById = accountPort.findAll().stream()
                .map(TradingAccount::from)
                .collect(Collectors.toMap(TradingAccount::id, a -> a));
        var userIds = accountsById.values().stream().map(TradingAccount::userId).distinct().toList();
        Map<UUID, TradingUserProfile> profilesByUserId = tradingUserProfilePort.findAllByUserIds(userIds);
        var strategyIds = strategies.stream().map(Strategy::id).toList();
        Map<UUID, StrategyCycle> cyclesById = strategyCycleStore.findLatestByStrategyIds(strategyIds);

        List<BatchContext> contexts = new ArrayList<>();
        for (Strategy strategy : strategies) {
            try {
                TradingAccount account = accountsById.get(strategy.accountId());
                StrategyCycle currentCycle = cyclesById.get(strategy.id());
                if (currentCycle == null) {
                    throw new NoSuchElementException("활성 사이클 없음: strategyId=" + strategy.id());
                }
                // 종료된 사이클 재선택 차단 — rotation이 PAUSE에도 실패한 경우(DB 장애 등) 새 사이클 없이 종료 사이클만 남는 좀비 상태
                if (currentCycle.isEnded()) {
                    IllegalStateException zombie = new IllegalStateException(
                            "[좀비 사이클] 최신 사이클이 이미 종료됨(endDate=" + currentCycle.endDate()
                                    + ") — rotation 실패 추정, 전략 확인 후 수동 재등록 필요: strategyId=" + strategy.id());
                    log.error("[strategyId={}] {}", strategy.id(), zombie.getMessage());
                    errorReportPort.reportError(zombie);
                    continue;
                }
                if (account == null) {
                    throw new NoSuchElementException("계좌를 찾을 수 없습니다: " + strategy.accountId());
                }
                TradingUserProfile userProfile = profilesByUserId.get(account.userId());
                if (userProfile == null) {
                    throw new NoSuchElementException("사용자를 찾을 수 없습니다: " + account.userId());
                }
                contexts.add(new BatchContext(strategy, currentCycle, account, userProfile));
            } catch (Exception e) {
                log.error("[strategyId={}] 컨텍스트 조회 오류: {}", strategy.id(), e.getMessage(), e);
                errorReportPort.reportError(e);
            }
        }
        return contexts;
    }
}
