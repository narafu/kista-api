package com.kista.tradingcore.trading.application.service.support;

import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

// 관리자 매매 오류 알림 — adapter.in(스케쥴러)이 application.event를 직접 참조하지 않도록 우회하는 경유지
@Component
@RequiredArgsConstructor
public class TradingErrorReporter {

    private final ApplicationEventPublisher eventPublisher; // 관리자 오류 알림 이벤트 발행

    public void reportError(Exception e) {
        eventPublisher.publishEvent(new TradingErrorEvent(null, e.getMessage()));
    }
}
