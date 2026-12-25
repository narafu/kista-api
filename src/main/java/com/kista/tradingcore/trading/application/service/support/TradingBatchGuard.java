package com.kista.tradingcore.trading.application.service.support;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.tradingcore.trading.domain.model.BatchContext;

import java.util.Optional;
import java.util.function.Supplier;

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
    // 주문에 영향이 없는 기록 실패이거나, 같은 날 뒤 단계가 같은 사유를 사용자에게 다시 알리는 경우도 관리자에게만 알린다
    public <T> Optional<T> runSafely(String phase, BatchContext ctx, boolean notifyUser, ThrowingSupplier<T> supplier) throws InterruptedException {
        return runSafely(phase, ctx, notifyUser, () -> stageFailureMessage(phase), supplier);
    }

    // 단계 실패의 기본 사용자 문구
    public static String stageFailureMessage(String phase) {
        return phase + " 단계에서 오류가 발생했습니다. 관리자가 확인 중입니다.";
    }

    // userMessage: 어디까지 끝났는지에 따라 사용자 문구가 달라지는 단계용 — 실패한 뒤, 사용자에게 알릴 때만 부른다
    public <T> Optional<T> runSafely(String phase, BatchContext ctx, boolean notifyUser, Supplier<String> userMessage, ThrowingSupplier<T> supplier) throws InterruptedException {
        try {
            return Optional.ofNullable(supplier.get());
        } catch (InterruptedException e) {
            throw e; // InterruptedException은 삼키지 않음
        } catch (Exception e) {
            log.error("[strategyId={}] {} 오류: {}", ctx.strategy().id(), phase, e.getMessage(), e);
            notifyErrorSafely(ctx, e, notifyUser, userMessage);
            return Optional.empty();
        }
    }

    // 배치가 주문을 일부러 내지 않았음을 사용자에게 알린다 — 관리자 알림은 호출부가 따로 챙긴다
    public void notifySkipped(BatchContext ctx, String message) {
        notifyUser(ctx, "주문 건너뜀", message);
    }

    // 사용자에게 계좌·종목·전략을 붙인 고정 문구 1건
    private void notifyUser(BatchContext ctx, String title, String message) {
        try {
            eventPublisher.publishEvent(new TradingProblemEvent(ctx.userProfile().userId(), title,
                    "[%s %s %s] %s".formatted(ctx.account().nickname(), ctx.strategy().ticker(), ctx.strategy().type().getDescription(), message)));
        } catch (Exception notifyEx) {
            log.warn("[strategyId={}] 사용자 알림 실패: {}", ctx.strategy().id(), notifyEx.getMessage());
        }
    }

    // 관리자에겐 원문, 사용자에겐 고정 문구 — 원문엔 증권사 응답 바디·요청 URL 등 내부 정보가 실린다
    private void notifyErrorSafely(BatchContext ctx, Exception e, boolean notifyUser, Supplier<String> userMessage) {
        try {
            eventPublisher.publishEvent(new TradingErrorEvent(e.getMessage()));
        } catch (Exception notifyEx) {
            log.warn("[strategyId={}] 관리자 오류 알림 실패: {}", ctx.strategy().id(), notifyEx.getMessage());
        }
        if (notifyUser) notifyUser(ctx, "매매 오류 발생", userMessage.get());
    }
}
