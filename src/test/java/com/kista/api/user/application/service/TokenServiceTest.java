package com.kista.api.user.application.service;

import com.kista.shared.support.FixedClockTestConfig;
import java.time.Clock;
import com.kista.api.user.application.event.UserSessionsEndedEvent;
import com.kista.api.user.application.event.UserSessionsRevokedEvent;
import com.kista.api.user.domain.auth.InvalidRefreshTokenException;
import com.kista.api.user.domain.auth.RefreshToken;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.auth.TokenRefreshResult;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.adapter.out.persistence.auth.RefreshTokenStore;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.support.DomainFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.QueryTimeoutException;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import com.kista.shared.kernel.NotificationChannel;

@ExtendWith(MockitoExtension.class)
class TokenServiceTest {

    static final String KEY = "dGVzdC1hZXMtMzItYnl0ZXMta2V5LXBhZGRpbmchISE="; // 테스트 AES 키(Base64)

    @Mock RefreshTokenStore refreshTokenStore;
    @Mock RedisBlacklistAdapter redisBlacklistAdapter;
    @Mock UserPort userPort;
    @Mock ApplicationEventPublisher eventPublisher;
    final Clock clock = FixedClockTestConfig.FIXED; // 고정 시각
    final RefreshTokenSuccessorDeriver deriver = new RefreshTokenSuccessorDeriver(KEY);
    @Mock ConsentService consentService;
    TokenService tokenService;

    @BeforeEach
    void setUp() {
        tokenService = new TokenService(refreshTokenStore, redisBlacklistAdapter, userPort, consentService, clock, deriver, eventPublisher);
    }

    private static final UUID USER_ID = UUID.randomUUID();

    @Test
    void issueRefreshToken_savesHashedToken() {
        String rawToken = tokenService.issueRefreshToken(USER_ID, "Mozilla/5.0", null);

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenStore).save(captor.capture());

        RefreshToken saved = captor.getValue();
        assertThat(saved.userId()).isEqualTo(USER_ID);
        assertThat(saved.tokenHash()).isEqualTo(TokenService.sha256Hex(rawToken));
        assertThat(saved.id()).isNull();
        assertThat(saved.rotatedAt()).isNull(); // 신규 발급 — 미회전
        assertThat(saved.expiresAt()).isEqualTo(Instant.now(clock).plus(Duration.ofDays(5))); // 쿠키 maxAge와 같은 값
        assertThat(saved.sessionStartedAt()).isEqualTo(Instant.now(clock)); // 로그인마다 새 세션
    }

    // 회전해도 세션 시작 시각은 그대로이고, 만료·쿠키 수명은 로그인 후 90일에서 잘린다
    @ParameterizedTest(name = "로그인 {0} 뒤 회전 → 새 RT 수명 {1}")
    @CsvSource({"P10D, P5D", "P85D, P5D", "P87D, P3D", "P89DT23H, PT1H"})
    void refresh_capsExpiryAtSessionMax(Duration sinceLogin, Duration expected) {
        String rawToken = "agingToken";
        String hash = TokenService.sha256Hex(rawToken);
        Instant now = Instant.now(clock);
        Instant startedAt = now.minus(sinceLogin);
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(
                new RefreshToken(UUID.randomUUID(), USER_ID, hash, "ua", future(), null, now, startedAt)));
        given(refreshTokenStore.markRotated(eq(hash), any())).willReturn(1);
        given(userPort.findByIdOrThrow(USER_ID)).willReturn(mockUser());

        TokenRefreshResult result = tokenService.refresh(rawToken, "ua");

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenStore).save(captor.capture());
        assertThat(captor.getValue().sessionStartedAt()).isEqualTo(startedAt);
        assertThat(captor.getValue().expiresAt()).isEqualTo(now.plus(expected));
        assertThat(result.refreshTokenRemaining()).isEqualTo(expected);
    }

    // 다시 로그인하면 이 브라우저가 들고 있던 토큰만 지운다 — User-Agent가 같은 다른 기기의 세션은 그대로 둔다
    @Test
    void issueRefreshToken_deletesOnlyPresentedToken() {
        String previous = "previousRawToken";
        String hash = TokenService.sha256Hex(previous);
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(makeRt(hash, future(), null)));

        tokenService.issueRefreshToken(USER_ID, "Mozilla/5.0", previous);

        verify(refreshTokenStore).deleteByTokenHash(hash);
        verify(refreshTokenStore, never()).deleteAllByUserId(any()); // 다른 기기 세션은 건드리지 않는다
        verify(refreshTokenStore).save(any());
    }

    // 갱신 응답을 잃어 회전된 RT를 들고 다시 로그인하면 아무도 받지 못한 후계도 함께 지운다
    @Test
    void issueRefreshToken_rotatedPresentedToken_deletesSuccessorToo() {
        String previous = "rotatedRawToken";
        String hash = TokenService.sha256Hex(previous);
        String successorHash = TokenService.sha256Hex(deriver.successorOf(previous));
        given(refreshTokenStore.findByTokenHash(any())).willReturn(Optional.empty());
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(makeRt(hash, future(), Instant.now(clock))));
        given(refreshTokenStore.findByTokenHash(successorHash)).willReturn(Optional.of(makeRt(successorHash, future(), null)));

        tokenService.issueRefreshToken(USER_ID, "Mozilla/5.0", previous);

        verify(refreshTokenStore).deleteByTokenHash(hash);
        verify(refreshTokenStore).deleteByTokenHash(successorHash);
    }

    @Test
    void issueRefreshToken_withoutPresentedToken_deletesNothing() {
        tokenService.issueRefreshToken(USER_ID, "Mozilla/5.0", null);

        verify(refreshTokenStore, never()).deleteByTokenHash(any());
        verify(refreshTokenStore).save(any());
    }

    // 정상 회전: markRotated 승자 → 결정적 후계 저장·반환
    @Test
    void refresh_validToken_rotatesAndIssuesDerivedSuccessor() {
        String rawToken = "validRawToken12345";
        String hash = TokenService.sha256Hex(rawToken);
        String successor = deriver.successorOf(rawToken);
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(makeRt(hash, future(), null)));
        given(refreshTokenStore.markRotated(eq(hash), any())).willReturn(1);
        given(userPort.findByIdOrThrow(USER_ID)).willReturn(mockUser());
        var consent = new com.kista.api.user.domain.model.ConsentRequirement(
                com.kista.api.user.domain.model.ConsentKind.EXISTING, "v1", java.util.List.of(), future());
        given(consentService.requirementFor(any())).willReturn(consent);

        TokenRefreshResult result = tokenService.refresh(rawToken, "ua");

        assertThat(result.consent()).isEqualTo(consent); // 새 AT의 동의 클레임 원천

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenStore).save(captor.capture());
        assertThat(captor.getValue().tokenHash()).isEqualTo(TokenService.sha256Hex(successor));
        assertThat(result.newRawRefreshToken()).isEqualTo(successor);
        assertThat(result.userId()).isEqualTo(USER_ID);
        assertThat(result.userStatus()).isEqualTo(mockUser().status()); // AT status 클레임 원천
    }

    // 응답 유실 후 재시도: T 회전됨, 후계 미회전 존재 → 같은 후계 반환, 저장·폐기 없음
    @Test
    void refresh_rotatedWithLiveSuccessor_returnsSameSuccessor() {
        assertRetryReturnsSameSuccessor(Instant.now(clock).minusSeconds(30));
    }

    // 재시도 허용 창 경계: 정확히 1일 경과는 같은 후계 반환
    @Test
    void refresh_rotatedExactlyRetryWindowAgo_returnsSameSuccessor() {
        assertRetryReturnsSameSuccessor(Instant.now(clock).minus(Duration.ofDays(1)));
    }

    // 1일+1초 경과 → 이 기기만 거부. 아무도 쓰지 않은 후계는 지워 탈취자가 이어 쓰지 못하게 하고 다른 기기는 유지
    @Test
    void refresh_rotatedBeyondRetryWindow_rejectsAndDeletesOnlySuccessor() {
        String rawToken = "oldRotatedToken";
        String hash = TokenService.sha256Hex(rawToken);
        String successorHash = TokenService.sha256Hex(deriver.successorOf(rawToken));
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(
                Optional.of(makeRt(hash, future(), Instant.now(clock).minus(Duration.ofDays(1)).minusSeconds(1))));
        given(refreshTokenStore.findByTokenHash(successorHash))
                .willReturn(Optional.of(makeRt(successorHash, future(), null)));

        assertThatThrownBy(() -> tokenService.refresh(rawToken, "ua"))
                .isInstanceOf(InvalidRefreshTokenException.class);
        verify(refreshTokenStore).deleteByTokenHash(successorHash);
        verify(refreshTokenStore, never()).save(any());
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
        verify(redisBlacklistAdapter, never()).markClaimsChanged(any(), any());
    }

    private void assertRetryReturnsSameSuccessor(Instant rotatedAt) {
        String rawToken = "rotatedToken";
        String hash = TokenService.sha256Hex(rawToken);
        String successor = deriver.successorOf(rawToken);
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(makeRt(hash, future(), rotatedAt)));
        given(refreshTokenStore.findByTokenHash(TokenService.sha256Hex(successor)))
                .willReturn(Optional.of(makeRt(TokenService.sha256Hex(successor), Instant.now(clock).plusSeconds(90), null)));
        given(userPort.findByIdOrThrow(USER_ID)).willReturn(mockUser());

        TokenRefreshResult result = tokenService.refresh(rawToken, "ua");

        assertThat(result.newRawRefreshToken()).isEqualTo(successor);
        assertThat(result.refreshTokenRemaining()).isEqualTo(Duration.ofSeconds(90)); // 후계에 저장된 만료까지
        verify(refreshTokenStore, never()).save(any());
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    // grace 안 T0 재제시, S1 회전·S2 미사용 → 체인 따라가 S2 반환, 폐기·저장 없음
    @Test
    void refresh_withinGraceSuccessorRotated_followsChainToS2() {
        String t0 = "chainToken";
        String s1 = deriver.successorOf(t0);
        String s2 = deriver.successorOf(s1);
        stubChain(t0, Instant.now(clock).minusSeconds(30), s1, s2, true);
        given(userPort.findByIdOrThrow(USER_ID)).willReturn(mockUser());

        TokenRefreshResult result = tokenService.refresh(t0, "ua");

        assertThat(result.newRawRefreshToken()).isEqualTo(s2);
        assertThat(result.refreshTokenRemaining()).isEqualTo(Duration.ofSeconds(90)); // 체인 끝 S2의 만료까지
        verify(refreshTokenStore, never()).save(any());
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    // grace 밖 같은 상태(후계 사용 후 T 재제시, 탈취 RT 재사용) → 전체 세션 폐기
    @Test
    void refresh_beyondGraceSuccessorRotated_revokesAllSessions() {
        String t0 = "stolenToken";
        String s1 = deriver.successorOf(t0);
        stubChain(t0, Instant.now(clock).minusSeconds(120), s1, deriver.successorOf(s1), true);

        assertThatThrownBy(() -> tokenService.refresh(t0, "ua"))
                .isInstanceOf(InvalidRefreshTokenException.class);
        verify(refreshTokenStore).deleteAllByUserId(USER_ID);
        verify(redisBlacklistAdapter).markClaimsChanged(USER_ID, TokenConstants.REVOCATION_TTL); // 이미 발급된 AT도 함께 무효화
    }

    // grace 안 체인 도중 행 없음 → 이 기기만 거부, 폐기 없음
    @Test
    void refresh_withinGraceChainRowMissing_rejectsWithoutRevoke() {
        String t0 = "chainGapToken";
        String s1 = deriver.successorOf(t0);
        stubChain(t0, Instant.now(clock).minusSeconds(30), s1, deriver.successorOf(s1), false);

        assertThatThrownBy(() -> tokenService.refresh(t0, "ua"))
                .isInstanceOf(InvalidRefreshTokenException.class);
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    // T0(회전됨)·S1(회전됨) 시드, S2는 s2Exists일 때 미회전으로 시드
    private void stubChain(String t0, Instant t0RotatedAt, String s1, String s2, boolean s2Exists) {
        String h0 = TokenService.sha256Hex(t0);
        String h1 = TokenService.sha256Hex(s1);
        String h2 = TokenService.sha256Hex(s2);
        given(refreshTokenStore.findByTokenHash(h0)).willReturn(Optional.of(makeRt(h0, future(), t0RotatedAt)));
        given(refreshTokenStore.findByTokenHash(h1)).willReturn(Optional.of(makeRt(h1, future(), Instant.now(clock).minusSeconds(10))));
        lenient().when(refreshTokenStore.findByTokenHash(h2)).thenReturn(s2Exists ? Optional.of(makeRt(h2, Instant.now(clock).plusSeconds(90), null)) : Optional.empty());
    }

    // 후계 없음(로그아웃·재로그인으로 삭제) → 이 기기만 거부, 폐기 없음
    @Test
    void refresh_noSuccessor_rejectsWithoutRevoke() {
        String rawToken = "orphanToken";
        String hash = TokenService.sha256Hex(rawToken);
        given(refreshTokenStore.findByTokenHash(hash))
                .willReturn(Optional.of(makeRt(hash, future(), Instant.now(clock).minusSeconds(120))));
        given(refreshTokenStore.findByTokenHash(TokenService.sha256Hex(deriver.successorOf(rawToken))))
                .willReturn(Optional.empty());

        assertThatThrownBy(() -> tokenService.refresh(rawToken, "ua"))
                .isInstanceOf(InvalidRefreshTokenException.class);
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    // markRotated=0(경쟁 패자) → T 재조회 없이 후계 조회 경로로 같은 후계 반환
    @Test
    void refresh_lostRace_returnsSameSuccessorWithoutRereadingToken() {
        String rawToken = "raceToken";
        String hash = TokenService.sha256Hex(rawToken);
        String successor = deriver.successorOf(rawToken);
        String successorHash = TokenService.sha256Hex(successor);
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(makeRt(hash, future(), null))); // stale: 미회전
        given(refreshTokenStore.markRotated(eq(hash), any())).willReturn(0);
        given(refreshTokenStore.findByTokenHash(successorHash)).willReturn(Optional.of(makeRt(successorHash, future(), null)));
        given(userPort.findByIdOrThrow(USER_ID)).willReturn(mockUser());

        TokenRefreshResult result = tokenService.refresh(rawToken, "ua");

        assertThat(result.newRawRefreshToken()).isEqualTo(successor);
        verify(refreshTokenStore, times(1)).findByTokenHash(hash); // T 재조회 없음
        verify(refreshTokenStore, never()).save(any());
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    @Test
    void deriver_deterministicKeyDependentAndBase64Url43() {
        String out = deriver.successorOf("abc");
        assertThat(deriver.successorOf("abc")).isEqualTo(out);
        assertThat(deriver.successorOf("abd")).isNotEqualTo(out);
        assertThat(out).hasSize(43).matches("[A-Za-z0-9_-]{43}");
        String otherKey = java.util.Base64.getEncoder().encodeToString("another-32-bytes-key-padding!!!!!".getBytes());
        assertThat(new RefreshTokenSuccessorDeriver(otherKey).successorOf("abc")).isNotEqualTo(out);
    }

    @Test
    void refresh_unknownToken_throws() {
        given(refreshTokenStore.findByTokenHash(any())).willReturn(Optional.empty());
        assertThatThrownBy(() -> tokenService.refresh("unknown", "ua"))
                .isInstanceOf(InvalidRefreshTokenException.class)
                .hasMessageContaining("유효하지 않은");
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    @Test
    void refresh_expiredToken_throwsAndCleansUp() {
        String raw = "expiredToken";
        String hash = TokenService.sha256Hex(raw);
        RefreshToken expired = makeRt(hash, Instant.now(clock).minusSeconds(1), null);

        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(expired));

        assertThatThrownBy(() -> tokenService.refresh(raw, "ua"))
                .isInstanceOf(InvalidRefreshTokenException.class)
                .hasMessageContaining("만료된");
        verify(refreshTokenStore).deleteByTokenHash(hash);
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    @Test
    void logout_withJti_deletesRtAndBlacklistsJti() {
        String raw = "logoutToken";
        String hash = TokenService.sha256Hex(raw);
        RefreshToken rt = makeRt(hash, Instant.now(clock).plusSeconds(1000), null);
        String jti = UUID.randomUUID().toString();
        Instant atExpiresAt = Instant.now(clock).plusSeconds(3600); // 미래 만료

        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(rt));

        tokenService.logout(raw, jti, atExpiresAt, null);

        verify(refreshTokenStore).deleteByTokenHash(hash);
        ArgumentCaptor<Duration> ttlCaptor = ArgumentCaptor.forClass(Duration.class);
        verify(redisBlacklistAdapter).addJti(eq(jti), ttlCaptor.capture());
        assertThat(ttlCaptor.getValue()).isPositive(); // remaining > 0
    }

    // 갱신 응답과 엇갈려 옛 RT로 로그아웃해도 이미 만들어진 후계까지 지운다(로그아웃 뒤 세션이 살아남지 않게)
    @Test
    void logout_withRotatedToken_deletesWholeSuccessorChain() {
        String t0 = "rotatedBeforeLogout";
        String s1 = deriver.successorOf(t0);
        String s2 = deriver.successorOf(s1);
        stubChain(t0, Instant.now(clock).minusSeconds(30), s1, s2, true);

        tokenService.logout(t0, null, null, null);

        for (String raw : new String[]{t0, s1, s2}) {
            verify(refreshTokenStore).deleteByTokenHash(TokenService.sha256Hex(raw));
        }
    }

    // Redis 장애로 AT를 차단하지 못해도 RT 삭제는 남아야 한다 — 예외가 나가면 트랜잭션이 롤백돼 RT가 되살아난다
    @Test
    void logout_blacklistUnavailable_stillDeletesRt() {
        String hash = TokenService.sha256Hex("logoutRedisDown");
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(makeRt(hash, future(), null)));
        willThrow(new QueryTimeoutException("redis")).given(redisBlacklistAdapter).addJti(any(), any());

        tokenService.logout("logoutRedisDown", "jti", Instant.now(clock).plusSeconds(3600), null);

        verify(refreshTokenStore).deleteByTokenHash(hash);
    }

    // user_agent 컬럼(512자)보다 긴 헤더가 로그인·갱신을 500으로 막지 않게 잘라 쓴다
    @Test
    void issueRefreshToken_longUserAgent_isTruncatedToColumnLength() {
        tokenService.issueRefreshToken(USER_ID, "a".repeat(600), null);

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenStore).save(captor.capture());
        assertThat(captor.getValue().userAgent()).hasSize(512);
    }

    @Test
    void logout_withExpiredAt_skipsJtiBlacklist() {
        String raw = "logoutToken2";
        String hash = TokenService.sha256Hex(raw);
        RefreshToken rt = makeRt(hash, Instant.now(clock).plusSeconds(1000), null);
        String jti = UUID.randomUUID().toString();
        Instant alreadyExpired = Instant.now(clock).minusSeconds(1); // 이미 만료된 AT

        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(rt));

        tokenService.logout(raw, jti, alreadyExpired, null);

        verify(refreshTokenStore).deleteByTokenHash(hash);
        verify(redisBlacklistAdapter, never()).addJti(any(), any()); // 만료된 AT는 블랙리스트 생략
    }

    @Test
    void logout_withNullJti_skipsJtiBlacklist() {
        String raw = "logoutToken3";
        String hash = TokenService.sha256Hex(raw);
        RefreshToken rt = makeRt(hash, Instant.now(clock).plusSeconds(1000), null);

        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(rt));

        tokenService.logout(raw, null, null, null); // jti 없이 호출 (AT 파싱 실패 케이스)

        verify(refreshTokenStore).deleteByTokenHash(hash);
        verify(redisBlacklistAdapter, never()).addJti(any(), any()); // jti 없으면 블랙리스트 생략
    }

    @Test
    void logout_withoutRefreshToken_stillBlacklistsJti() {
        String jti = UUID.randomUUID().toString();

        tokenService.logout(null, jti, Instant.now(clock).plusSeconds(3600), null); // RT 쿠키 없이 AT만 제시

        verify(redisBlacklistAdapter).addJti(eq(jti), any());
        verify(refreshTokenStore, never()).deleteByTokenHash(any());
    }

    @Test
    void logout_unknownRefreshToken_stillBlacklistsJti() {
        String jti = UUID.randomUUID().toString();
        given(refreshTokenStore.findByTokenHash(any())).willReturn(Optional.empty());

        tokenService.logout("alreadyRotatedOrGone", jti, Instant.now(clock).plusSeconds(3600), null);

        verify(redisBlacklistAdapter).addJti(eq(jti), any());
    }

    @Test
    void logout_unknownToken_noOp() {
        given(refreshTokenStore.findByTokenHash(any())).willReturn(Optional.empty());
        tokenService.logout("unknownToken", null, null, null);
        verify(redisBlacklistAdapter, never()).addJti(any(), any());
    }

    @Test
    void logout_withRefreshToken_publishesSessionsEndedForItsOwner() {
        String hash = TokenService.sha256Hex("ownerToken");
        given(refreshTokenStore.findByTokenHash(hash)).willReturn(Optional.of(makeRt(hash, future(), null)));

        tokenService.logout("ownerToken", "jti", future(), UUID.randomUUID()); // AT 사용자와 달라도 지운 RT의 주인으로 통지한다

        verify(eventPublisher).publishEvent(new UserSessionsEndedEvent(USER_ID));
    }

    @Test
    void logout_withoutUsableRefreshToken_publishesSessionsEndedForAccessTokenUser() {
        given(refreshTokenStore.findByTokenHash(any())).willReturn(Optional.empty());

        tokenService.logout("alreadyGone", "jti", future(), USER_ID);
        tokenService.logout(null, "jti", future(), USER_ID); // RT 쿠키 없음

        verify(eventPublisher, times(2)).publishEvent(new UserSessionsEndedEvent(USER_ID));
    }

    @Test
    void logout_unknownUser_publishesNothing() {
        given(refreshTokenStore.findByTokenHash(any())).willReturn(Optional.empty());

        tokenService.logout("unknownToken", null, null, null);

        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void refresh_reuseDetected_publishesSessionsEnded() {
        String t0 = "reusedForEvent";
        String s1 = deriver.successorOf(t0);
        stubChain(t0, Instant.now(clock).minusSeconds(120), s1, deriver.successorOf(s1), true);

        assertThatThrownBy(() -> tokenService.refresh(t0, "ua")).isInstanceOf(InvalidRefreshTokenException.class);

        verify(eventPublisher).publishEvent(new UserSessionsEndedEvent(USER_ID));
        verify(eventPublisher).publishEvent(new UserSessionsRevokedEvent(USER_ID)); // 푸시 등록 삭제
    }

    @Test
    void sha256Hex_deterministicAndLength64() {
        String hash = TokenService.sha256Hex("test");
        assertThat(hash).hasSize(64);
        assertThat(TokenService.sha256Hex("test")).isEqualTo(hash);
    }

    private Instant future() {
        return Instant.now(clock).plus(Duration.ofHours(120));
    }

    private RefreshToken makeRt(String hash, Instant expiresAt, Instant rotatedAt) {
        return new RefreshToken(UUID.randomUUID(), USER_ID, hash, "ua", expiresAt, rotatedAt, Instant.now(clock), Instant.now(clock));
    }

    private User mockUser() {
        return DomainFixtures.activeUser(USER_ID, NotificationChannel.FCM);
    }
}
