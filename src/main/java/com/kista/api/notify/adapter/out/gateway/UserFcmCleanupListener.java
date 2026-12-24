package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.kernel.UserDeletedEvent;
import com.kista.api.user.application.event.UserSessionsRevokedEvent;
import com.kista.api.notify.application.port.output.FcmDeviceTokenPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// 사용자 탈퇴·전체 세션 폐기 — FCM 디바이스 토큰·FID 삭제 (탈퇴 쪽은 기존 UserCascadeDeleter에 누락돼 있던 결함 수정,
// 발견 시점 함께 수정: 탈퇴 후에도 FCM 토큰이 남아 존재하지 않는 사용자에게 알림을 계속 시도하던 상태였음)
@Component
@RequiredArgsConstructor
class UserFcmCleanupListener {

    private final FcmDeviceTokenPort fcmDeviceTokenPort;

    // AFTER_COMMIT 시점엔 발행 트랜잭션이 이미 커밋돼 REQUIRED 삭제가 합류만 하고 반영되지 않는다 — 새 트랜잭션으로 연다
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onUserDeleted(UserDeletedEvent event) {
        fcmDeviceTokenPort.deleteAllByUserId(event.userId());
    }

    // 탈취가 의심되는 전체 세션 폐기 — 탈취한 쪽 기기가 알림을 계속 받지 않게 모두 지운다. 정상 기기는 다시 로그인하면 등록된다.
    // 실패해 늦게 재발행되면 그사이 새로 등록한 것까지 지우지만, ui가 앱에 들어올 때마다 다시 등록해 회복된다
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onSessionsRevoked(UserSessionsRevokedEvent event) {
        fcmDeviceTokenPort.deleteAllByUserId(event.userId());
    }
}
