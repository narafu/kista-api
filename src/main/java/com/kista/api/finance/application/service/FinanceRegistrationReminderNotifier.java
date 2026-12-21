package com.kista.api.finance.application.service;

import com.kista.api.finance.application.event.FinanceRegistrationReminderDueEvent;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import com.kista.api.finance.application.port.output.FinanceTransactionPort;
import com.kista.api.finance.domain.model.FinanceScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

// 가계부를 쓰는(기록이 한 번이라도 있는) ACTIVE 사용자 중 이번 달 등록이 없는 사람에게 알림을 요청한다(매매만 쓰는
// 사용자에게는 보내지 않는다). 이 모듈은 등록 여부만 판단하고 발송(채널 라우팅·사용자 알림 설정 게이트)은
// FinanceRegistrationReminderDueEvent 구독자(notify)가 맡는다. 가계부 사용자인지는 내 개인 ∪ 현재 그룹
// 기록으로, 이번 달 등록 여부는 현재 그룹원 개인 기록까지 보므로 그룹 내 누구든 등록했으면 스킵된다. 사용자마다 그룹 조회 + 기록 유무 EXISTS 한 쿼리를 순차로 돈다 — 초대제 소규모 사용자 수
// 전제라 virtual thread 팬아웃을 두지 않는다. 설정 게이트를 finance가 읽지 않는 대가로 알림 off 사용자도 조회한다 —
// 커지면 FinanceMemberPort에 알림 활성 사용자 id 조회를 추가할 것.
@Component
@RequiredArgsConstructor
@Slf4j
public class FinanceRegistrationReminderNotifier {

    private static final String REMINDER_TITLE = "가계부 등록을 아직 안 하셨어요";
    private static final String BODY_ICON = "📒 "; // 본문 앞 유형 식별 아이콘 — 텔레그램·FCM body 공통(finance 소유)

    private final FinanceMemberPort financeMemberPort;          // ACTIVE 사용자 id 목록만 조회 (identity 조회)
    private final FinanceGroupPort financeGroupPort;
    private final FinanceTransactionPort financeTransactionPort; // 장부 기록 유무(거래·자산 합산 EXISTS)
    private final ApplicationEventPublisher eventPublisher;     // 리마인더 요청 이벤트 발행

    // 대상 월(month) 가계부 등록이 없는 사용자에게 알림 요청 — 트랜잭션 밖 스케쥴러 경로라 구독자는 동기 @EventListener로 받는다
    public void notifyUsersWithoutThisMonthRegistration(YearMonth month) {
        LocalDate from = month.atDay(1);
        LocalDate to = month.atEndOfMonth();
        String body = BODY_ICON + month.getMonthValue() + "월 가계부(자산·수입·소비·저축) 등록이 아직 없어요. 지금 등록해보세요.";

        for (UUID userId : financeMemberPort.activeMemberIds()) {
            // 한 사용자 실패가 나머지 알림을 막지 않게 사용자 단위로 격리한다
            try {
                FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
                if (financeTransactionPort.ledgerActivity(userId, scope.groupId(), from, to).needsReminder()) {
                    eventPublisher.publishEvent(new FinanceRegistrationReminderDueEvent(userId, REMINDER_TITLE, body));
                }
            } catch (Exception e) {
                log.warn("[userId={}] 가계부 등록 알림 요청 실패: {}", userId, e.getMessage());
            }
        }
    }
}
