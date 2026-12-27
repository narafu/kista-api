package com.kista.tradingcore.trading.adapter.in.event;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.tradingcore.trading.application.service.SplitGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

// 기동 시 메모리에만 있던 시세 비율 보정을 다시 건다
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // 보정은 매매하는 프로세스에만 필요하다
class SplitPriceRestoreListener {

    private final SplitGuard splitGuard;

    @EventListener(ApplicationReadyEvent.class)
    @Order(0) // 캘린더 기동 적재(HIGHEST_PRECEDENCE) 뒤, 매매 배치 재개(LOWEST_PRECEDENCE) 앞
    void onReady() {
        splitGuard.restoreOnStartup();
    }
}
