package com.kista.api.user.application.service;

import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.adapter.out.persistence.auth.RefreshTokenStore;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.port.output.UserSettingsPort;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.model.SignupNotCancellableException;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

// 동의 전 신규의 저장 정보를 지운다 — "가입하지 않기"와 하루 뒤 자동 정리가 함께 쓴다.
// 회원이 된 적이 없어 탈퇴(소프트 삭제·UserDeletedEvent)를 타지 않고 행을 바로 지운다
@Slf4j
@Service
@RequiredArgsConstructor
public class SignupCanceller {

    private static final Duration RETENTION = Duration.ofDays(1); // 동의하지 않은 신규의 보관 기간 — 가입 시각부터

    private final UserPort userPort;
    private final UserSettingsPort userSettingsPort;
    private final RefreshTokenStore refreshTokenStore;
    private final AccountPort accountPort; // trading.accounts는 users FK가 없어 직접 확인한다
    private final RedisBlacklistAdapter redisBlacklistAdapter;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    public List<UUID> findExpired() {
        return userPort.findSignupPendingBefore(Instant.now(clock).minus(RETENTION));
    }

    // 가입 신청을 마쳤거나 남겨야 할 데이터(증권 계좌·가계부)가 있으면 지우지 않고 SignupNotCancellableException
    @Transactional
    public void cancel(UUID userId) {
        // 토큰 갱신은 RT 행을 잠근 뒤 FK로 users 행을 잠근다 — 같은 순서로 잡아야 교착하지 않는다. 취소가 거절되면 롤백돼 RT는 남는다
        refreshTokenStore.deleteAllByUserId(userId);
        // 동의와 동시에 오면 먼저 잠근 쪽이 이긴다 — 잠근 뒤 상태를 읽는다
        if (!userPort.lock(userId) || !userPort.findByIdOrThrow(userId).signupPending()
                || accountPort.countByUserId(userId) > 0) {
            throw new SignupNotCancellableException();
        }
        userSettingsPort.deleteByUserId(userId); // FK가 RESTRICT라 먼저 지운다. 푸시 토큰은 CASCADE
        try {
            if (!userPort.deleteSignupPending(userId)) throw new SignupNotCancellableException();
        } catch (DataIntegrityViolationException _) {
            throw new SignupNotCancellableException(); // 가계부·동의 기록이 참조한다
        }
        redisBlacklistAdapter.add(userId, TokenConstants.REVOCATION_TTL); // 이미 발급된 AT 차단
        log.info("[userId={}] 동의 전 가입 정보 삭제", userId);
    }
}
