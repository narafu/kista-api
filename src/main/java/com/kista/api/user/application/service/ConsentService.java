package com.kista.api.user.application.service;

import com.kista.api.user.application.event.NewUserRegisteredEvent;
import com.kista.api.user.application.port.output.ApprovalPolicyPort;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.config.TermsProperties;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.model.ConsentItem;
import com.kista.api.user.domain.model.ConsentKind;
import com.kista.api.user.domain.model.ConsentRequirement;
import com.kista.api.user.domain.model.ConsentVersionChangedException;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserConsent;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

// 약관 동의 — 지금 받을 동의를 판정하고 기록한다. 차단은 AT 클레임을 보는 JwtAuthFilter가 한다
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class ConsentService {

    private final UserPort userPort;
    private final TermsProperties terms; // 약관 버전·시행 시각·유예 기간
    private final ApprovalPolicyPort approvalPolicyPort; // 신규의 초기 상태 결정용
    private final RedisBlacklistAdapter redisBlacklistAdapter; // 동의 뒤 consent 클레임이 남은 옛 AT 무효화
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 지금 받아야 할 동의 — 필요 없거나 시행 전이면 null
    @Transactional(readOnly = true)
    public @Nullable ConsentRequirement requirementFor(User user) {
        List<TermsProperties.Version> effective = terms.effective(Instant.now(clock));
        if (effective.isEmpty()) return null; // 기능이 꺼져 있으면 동의 기록을 조회하지 않는다
        return requirement(user, userPort.findConsents(user.id()), effective);
    }

    // 동의 기록 — 이미 동의한 버전이면 아무것도 바꾸지 않는다. 신규는 여기서 가입 신청이 끝난다
    public void agree(UUID userId, String version, Collection<ConsentItem> items) {
        // 같은 회원의 동시 동의·가입 취소·정리를 직렬화한다 — 이 아래의 조회는 잠근 뒤의 최신 값이다
        if (!userPort.lock(userId)) throw new NoSuchElementException("사용자를 찾을 수 없습니다.");
        List<UserConsent> consents = userPort.findConsents(userId);
        if (agreedVersions(consents).contains(version)) return;

        User user = userPort.findByIdOrThrow(userId);
        Instant now = Instant.now(clock);
        ConsentRequirement required = requirement(user, consents, terms.effective(now));
        if (required == null || !required.version().equals(version)) {
            throw new ConsentVersionChangedException(terms.currentVersion(now));
        }
        if (!items.containsAll(required.items())) {
            throw new IllegalArgumentException("필수 항목에 모두 동의해야 합니다.");
        }

        userPort.saveConsents(required.items().stream()
                .map(item -> new UserConsent(userId, version, item, now)).toList());
        if (user.signupPending()) completeSignup(user);
        redisBlacklistAdapter.markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
        log.info("[userId={}] 약관 동의 기록: version={}", userId, version);
    }

    // 동의 시점의 승인 설정으로 상태를 정하고 관리자에게 가입을 알린다.
    // 잠금 조회 필수 — UserService.register와 같은 이유로 승인 설정 전환과 직렬화한다
    private void completeSignup(User user) {
        boolean active = user.role() == UserRole.ADMIN || !approvalPolicyPort.approvalRequiredForUpdate();
        if (userPort.completeSignup(user.id(), active ? UserStatus.ACTIVE : UserStatus.PENDING)) {
            eventPublisher.publishEvent(new NewUserRegisteredEvent(user.id()));
        }
    }

    private @Nullable ConsentRequirement requirement(User user, List<UserConsent> consents, List<TermsProperties.Version> effective) {
        if (effective.isEmpty()) return null;
        TermsProperties.Version current = effective.getLast();
        Set<String> agreed = agreedVersions(consents);
        if (agreed.contains(current.version())) return null;

        // 만 14세 확인은 한 번만 받는다
        boolean ageConfirmed = consents.stream().anyMatch(c -> c.item() == ConsentItem.AGE_OVER_14);
        List<ConsentItem> items = ageConfirmed
                ? List.of(ConsentItem.TERMS, ConsentItem.PRIVACY)
                : List.of(ConsentItem.AGE_OVER_14, ConsentItem.TERMS, ConsentItem.PRIVACY);
        if (user.signupPending()) return new ConsentRequirement(ConsentKind.SIGNUP, current.version(), items, null);

        // 기한은 마지막으로 동의한 버전 바로 다음 버전부터 센다 — 새 버전이 나올 때마다 밀린 기한이 다시 늘어나지 않게
        TermsProperties.Version firstMissed = current;
        for (TermsProperties.Version v : effective.reversed()) {
            if (agreed.contains(v.version())) break;
            firstMissed = v;
        }
        return new ConsentRequirement(ConsentKind.EXISTING, current.version(), items,
                firstMissed.effectiveAt().plus(terms.gracePeriod()));
    }

    // 동의를 마친 버전 — 한 버전의 항목은 한 트랜잭션에 함께 저장되고 TERMS는 늘 포함된다
    private static Set<String> agreedVersions(List<UserConsent> consents) {
        return consents.stream().filter(c -> c.item() == ConsentItem.TERMS)
                .map(UserConsent::termsVersion).collect(Collectors.toSet());
    }
}
