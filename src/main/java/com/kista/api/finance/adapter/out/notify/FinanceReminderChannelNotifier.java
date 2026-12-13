package com.kista.api.finance.adapter.out.notify;

import com.kista.api.finance.application.event.FinanceRegistrationReminderDueEvent;
import com.kista.api.notify.adapter.out.gateway.UserChannelNotifier;
import com.kista.shared.kernel.NotificationType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// finance가 발행하는 가계부 등록 리마인더 이벤트를 구독한다 — 05 R5에서 notify에서 발행 모듈로 옮겼다
// (market FearGreedAlertNotifier·benchmark BenchmarkAlertNotifier와 같은 자리: 업무 모듈이 무엇을 누구에게 보낼지 정하고 notify는 발송만).
// 발행 지점이 트랜잭션 밖 스케쥴러라 @TransactionalEventListener가 아닌 동기 @EventListener로 받는다.
// 이 클래스는 발행자 이벤트 → 유형·문구 매핑만 담당하고, 설정 게이트·채널 라우팅은 UserChannelNotifier가 맡는다.
@Component
@RequiredArgsConstructor
class FinanceReminderChannelNotifier {

    private final UserChannelNotifier userChannelNotifier; // 유형 무관 사용자 채널 라우팅

    @EventListener
    public void onReminderDue(FinanceRegistrationReminderDueEvent event) {
        userChannelNotifier.notify(event.userId(), NotificationType.FINANCE_REMINDER, event.title(), event.body());
    }
}
