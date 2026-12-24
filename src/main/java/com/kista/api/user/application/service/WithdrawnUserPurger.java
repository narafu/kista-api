package com.kista.api.user.application.service;

import com.kista.api.user.application.port.output.UserPort;
import com.kista.shared.kernel.WithdrawnUserPurgeEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

// 탈퇴 30일이 지난 사용자의 개인정보를 지운다 — 매매 원장은 남긴다 (decisions.md "탈퇴 30일 뒤 개인정보 비식별화")
@Service
@RequiredArgsConstructor
public class WithdrawnUserPurger {

    private static final Duration RETENTION = Duration.ofDays(30); // 탈퇴 시각부터

    private final UserPort userPort;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    public List<UUID> findTargets() {
        return userPort.findWithdrawnBefore(Instant.now(clock).minus(RETENTION));
    }

    // 비식별화와 발행을 한 트랜잭션에 둔다 — 비식별화된 사용자는 다시 대상이 되지 않으므로 이벤트가 빠지면 나머지 정리가 영영 돌지 않는다
    @Transactional
    public void purge(UUID userId) {
        if (!userPort.anonymizeWithdrawn(userId)) return; // 활성 사용자 — 리스너가 되돌릴 수 없는 삭제를 하므로 발행하지 않는다
        userPort.deleteConsents(userId);
        eventPublisher.publishEvent(new WithdrawnUserPurgeEvent(userId));
    }
}
