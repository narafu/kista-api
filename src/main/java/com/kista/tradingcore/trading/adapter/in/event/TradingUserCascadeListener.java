package com.kista.tradingcore.trading.adapter.in.event;

import com.kista.shared.kernel.UserDeletedEvent;
import com.kista.shared.kernel.WithdrawnUserPurgeEvent;
import com.kista.tradingcore.trading.application.service.UserTradingDataEraseService;
import com.kista.shared.platform.event.DurableEventListener;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 사용자 탈퇴 cascade — trading-core의 UserDeletedEvent 구독자를 이 리스너 하나로 모은다.
// 1) 계좌마다 전략 PAUSED + 증권사 미체결 취소(계좌 단건 삭제 AccountService.delete와 같은 정리, 실패는 관리자 알림 후 계속)
// 2) 한 트랜잭션에서 사이클·전략·계좌 정리 + 알림 프로필 tombstone — 실패하면 예외가 publication을 FAILED로 남기고
//    UserEventResubmitScheduler가 재발행하며 첫 실패 때 관리자에게 알린다(재기동을 기다리지 않음).
// 트랜잭션 경계는 단계마다 UserTradingDataEraseService가 연다 — 리스너에 @Transactional을 두면 증권사 HTTP가 트랜잭션 안에 들어가고,
// 경계를 아예 안 열면 AFTER_COMMIT 시점에 아직 묶여 있는 재발행 트랜잭션에 쓰기가 합류해 커밋되지 않는다(UserTradingDataEraseService 주석).
// 두 단계를 유스케이스 한 메서드로 묶지 않는다 — 내부 호출(self-invocation)은 프록시를 건너뛰어 단계별 전파 속성이 무시된다.
// 클래스 FQCN·메서드명은 EPR listener_id다 — 옮기면 미완료 row가 고아가 된다(docker-infra.md "배포 직전 EPR 정리 런북").
@Component
@RequiredArgsConstructor
public class TradingUserCascadeListener {

    private final UserTradingDataEraseService eraser; // 단계별 트랜잭션 경계를 가진 정리 유스케이스

    @DurableEventListener
    public void onUserDeleted(UserDeletedEvent event) {
        eraser.cancelOpenOrders(event.userId());
        eraser.erase(event.userId());
    }

    @DurableEventListener
    public void onWithdrawnUserPurge(WithdrawnUserPurgeEvent event) {
        // 탈퇴 때 정리가 실패했거나 누락된 계좌를 먼저 지운다(이미 지웠으면 아무 일도 하지 않는다) — 비식별화된 사용자는 다시 대상이 되지 않는다
        eraser.cancelOpenOrders(event.userId());
        eraser.erase(event.userId());
        eraser.purge(event.userId());
    }
}
