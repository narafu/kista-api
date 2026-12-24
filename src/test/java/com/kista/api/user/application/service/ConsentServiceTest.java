package com.kista.api.user.application.service;

import com.kista.api.support.DomainFixtures;
import com.kista.api.user.application.event.NewUserRegisteredEvent;
import com.kista.api.user.application.port.output.ApprovalPolicyPort;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.config.TermsProperties;
import com.kista.api.user.config.TermsProperties.Version;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.model.*;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.kista.api.user.domain.model.ConsentItem.AGE_OVER_14;
import static com.kista.api.user.domain.model.ConsentItem.PRIVACY;
import static com.kista.api.user.domain.model.ConsentItem.TERMS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConsentServiceTest {

    private static final Instant NOW = Instant.now(FixedClockTestConfig.FIXED);
    private static final Duration GRACE = Duration.ofDays(30);
    private static final Version V1 = new Version("v1", NOW.minus(Duration.ofDays(40)));
    private static final Version V2 = new Version("v2", NOW.minus(Duration.ofDays(5)));
    private static final Version FUTURE = new Version("v3", NOW.plusSeconds(1));

    @Mock UserPort userPort;
    @Mock ApprovalPolicyPort approvalPolicyPort;
    @Mock RedisBlacklistAdapter redisBlacklistAdapter;
    @Mock ApplicationEventPublisher eventPublisher;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        lenient().when(userPort.lock(userId)).thenReturn(true);
        lenient().when(userPort.completeSignup(any(), any())).thenReturn(true);
    }

    @Test
    void 시행_전이면_동의가_필요_없고_기록도_조회하지_않는다() {
        assertThat(service().requirementFor(member())).isNull();
        assertThat(service(FUTURE).requirementFor(newcomer(UserRole.USER))).isNull();
        verifyNoInteractions(userPort);
    }

    @Test
    void 동의_전_신규는_유예_없이_SIGNUP이다() {
        assertThat(service(V1, FUTURE).requirementFor(newcomer(UserRole.USER)))
                .isEqualTo(new ConsentRequirement(ConsentKind.SIGNUP, "v1", List.of(AGE_OVER_14, TERMS, PRIVACY), null));
    }

    @Test
    void 기존_회원은_시행부터_30일_기한을_받는다() {
        assertThat(service(V2).requirementFor(member()))
                .isEqualTo(new ConsentRequirement(ConsentKind.EXISTING, "v2", List.of(AGE_OVER_14, TERMS, PRIVACY), V2.effectiveAt().plus(GRACE)));
    }

    @Test
    void 현재_버전에_동의했으면_필요_없다() {
        agreedTo("v2", AGE_OVER_14, TERMS, PRIVACY);

        assertThat(service(V1, V2).requirementFor(member())).isNull();
    }

    @Test
    void 재동의에는_만14세_확인을_다시_묻지_않는다() {
        agreedTo("v1", AGE_OVER_14, TERMS, PRIVACY);

        assertThat(service(V1, V2).requirementFor(member()))
                .isEqualTo(new ConsentRequirement(ConsentKind.EXISTING, "v2", List.of(TERMS, PRIVACY), V2.effectiveAt().plus(GRACE)));
    }

    // 새 버전이 나올 때마다 기한이 다시 늘면 끝까지 동의하지 않고 쓸 수 있다
    @Test
    void 앞_버전에_동의하지_않은_회원의_기한은_앞_버전부터_센다() {
        assertThat(service(V1, V2).requirementFor(member()).dueAt()).isEqualTo(V1.effectiveAt().plus(GRACE));
    }

    @Test
    void 신규가_동의하면_가입_신청이_끝나고_알림이_한_번_나간다() {
        when(userPort.findByIdOrThrow(userId)).thenReturn(newcomer(UserRole.USER));
        when(approvalPolicyPort.approvalRequiredForUpdate()).thenReturn(true);

        service(V1).agree(userId, "v1", List.of(PRIVACY, TERMS, AGE_OVER_14));

        verify(userPort).saveConsents(List.of(consent("v1", AGE_OVER_14), consent("v1", TERMS), consent("v1", PRIVACY)));
        verify(userPort).completeSignup(userId, UserStatus.PENDING);
        verify(eventPublisher).publishEvent(new NewUserRegisteredEvent(userId));
        verify(redisBlacklistAdapter).markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
    }

    @Test
    void 승인이_필요_없으면_동의와_함께_활성화한다() {
        when(userPort.findByIdOrThrow(userId)).thenReturn(newcomer(UserRole.USER));
        when(approvalPolicyPort.approvalRequiredForUpdate()).thenReturn(false);

        service(V1).agree(userId, "v1", List.of(AGE_OVER_14, TERMS, PRIVACY));

        verify(userPort).completeSignup(userId, UserStatus.ACTIVE);
    }

    @Test
    void 관리자_신규는_승인_설정과_무관하게_활성으로_남는다() {
        when(userPort.findByIdOrThrow(userId)).thenReturn(newcomer(UserRole.ADMIN));

        service(V1).agree(userId, "v1", List.of(AGE_OVER_14, TERMS, PRIVACY));

        verify(userPort).completeSignup(userId, UserStatus.ACTIVE);
        verifyNoInteractions(approvalPolicyPort);
    }

    @Test
    void 기존_회원의_동의는_상태와_알림을_건드리지_않는다() {
        when(userPort.findByIdOrThrow(userId)).thenReturn(member());

        service(V1).agree(userId, "v1", List.of(AGE_OVER_14, TERMS, PRIVACY));

        verify(userPort, never()).completeSignup(any(), any());
        verifyNoInteractions(eventPublisher, approvalPolicyPort);
        verify(redisBlacklistAdapter).markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
    }

    @Test
    void 이미_동의한_버전이면_아무것도_바꾸지_않는다() {
        agreedTo("v1", AGE_OVER_14, TERMS, PRIVACY);

        service(V1).agree(userId, "v1", List.of());

        verify(userPort, never()).saveConsents(any());
        verifyNoInteractions(redisBlacklistAdapter, eventPublisher);
    }

    @Test
    void 항목이_빠지면_저장하지_않는다() {
        when(userPort.findByIdOrThrow(userId)).thenReturn(member());

        assertThatThrownBy(() -> service(V1).agree(userId, "v1", List.of(TERMS, PRIVACY))).isInstanceOf(IllegalArgumentException.class);

        verify(userPort, never()).saveConsents(any());
    }

    @Test
    void 지금_받을_버전이_아니면_현재_버전을_알려_준다() {
        when(userPort.findByIdOrThrow(userId)).thenReturn(member());

        assertVersionChanged(service(V1, V2), "v1", "v2");
        assertVersionChanged(service(V1, FUTURE), "v3", "v1");
        assertVersionChanged(service(FUTURE), "v3", null); // 시행 전
    }

    private void assertVersionChanged(ConsentService service, String requested, String current) {
        assertThatThrownBy(() -> service.agree(userId, requested, List.of(AGE_OVER_14, TERMS, PRIVACY)))
                .isInstanceOfSatisfying(ConsentVersionChangedException.class, e -> assertThat(e.getCurrentVersion()).isEqualTo(current));
        verify(userPort, never()).saveConsents(any());
    }

    private void agreedTo(String version, ConsentItem... items) {
        List<UserConsent> consents = new ArrayList<>();
        for (ConsentItem item : items) consents.add(consent(version, item));
        when(userPort.findConsents(userId)).thenReturn(consents);
    }

    private UserConsent consent(String version, ConsentItem item) {
        return new UserConsent(userId, version, item, NOW);
    }

    private User member() {
        return DomainFixtures.userWithStatus(userId, UserStatus.ACTIVE);
    }

    private User newcomer(UserRole role) {
        return new User(userId, "k", "신규", role == UserRole.ADMIN ? UserStatus.ACTIVE : UserStatus.PENDING, role,
                null, null, null, null, User.DEFAULT_CHANNEL, NOW);
    }

    private ConsentService service(Version... versions) {
        return new ConsentService(userPort, new TermsProperties(List.of(versions), GRACE), approvalPolicyPort, redisBlacklistAdapter,
                eventPublisher, FixedClockTestConfig.FIXED);
    }
}
