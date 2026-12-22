package com.kista.tradingcore.trading.application.service.support;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.domain.model.BatchContext;

import java.util.Optional;

// 전략별 단계 실행 격리 가드 — 실패 시 로그+관리자/사용자 알림 후 Optional.empty() 반환 (InterruptedException은 예외적으로 재throw)
@Component
@RequiredArgsConstructor
@Slf4j
public class TradingBatchGuard {

    private final ApplicationEventPublisher eventPublisher;

    @FunctionalInterface
    public interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    public <T> Optional<T> runSafely(String phase, BatchContext ctx, ThrowingSupplier<T> supplier) throws InterruptedException {
        return runSafely(phase, ctx, true, supplier);
    }

    // notifyUser=false: 자동 재시도·재개 실행 — 사용자에게 매시 같은 알림을 보내지 않는다(관리자 알림은 그대로). 재기동 재개처럼 재시도가 첫 실행이면 사용자는 다음 배치의 계획 제외 알림으로 안다
    public <T> Optional<T> runSafely(String phase, BatchContext ctx, boolean notifyUser, ThrowingSupplier<T> supplier) throws InterruptedException {
        try {
            return Optional.ofNullable(supplier.get());
        } catch (InterruptedException e) {
            throw e; // InterruptedException은 삼키지 않음
        } catch (Exception e) {
            log.error("[strategyId={}] {} 오류: {}", ctx.strategy().id(), phase, e.getMessage(), e);
            notifyErrorSafely(phase, ctx, e, notifyUser);
            return Optional.empty();
        }
    }

    // 사용자에게 계좌·종목을 붙인 고정 문구 1건 — 단계 실패가 아니라 배치가 일부러 건너뛴 경우(관리자 알림은 호출부가 따로 묶어 보낸다)
    public void notifyUser(BatchContext ctx, String message) {
        try {
            eventPublisher.publishEvent(new TradingErrorEvent(ctx.userProfile().userId(),
                    "[%s %s] %s".formatted(ctx.account().nickname(), ctx.strategy().ticker(), message)));
        } catch (Exception notifyEx) {
            log.warn("[strategyId={}] 사용자 알림 실패: {}", ctx.strategy().id(), notifyEx.getMessage());
        }
    }

    // 관리자에겐 원문, 사용자에겐 고정 문구 — 원문엔 증권사 응답 바디·요청 URL 등 내부 정보가 실린다
    private void notifyErrorSafely(String phase, BatchContext ctx, Exception e, boolean notifyUser) {
        try {
            eventPublisher.publishEvent(new TradingErrorEvent(null, e.getMessage()));
        } catch (Exception notifyEx) {
            log.warn("[strategyId={}] 관리자 오류 알림 실패: {}", ctx.strategy().id(), notifyEx.getMessage());
        }
        if (!notifyUser) return;
        try {
            eventPublisher.publishEvent(new TradingErrorEvent(ctx.userProfile().userId(),
                    "[%s %s] %s 단계에서 오류가 발생했습니다. 관리자가 확인 중입니다.".formatted(
                            ctx.account().nickname(), ctx.strategy().ticker(), phase)));
        } catch (Exception notifyEx) {
            log.warn("[strategyId={}] 사용자 오류 알림 실패: {}", ctx.strategy().id(), notifyEx.getMessage());
        }
    }
}
