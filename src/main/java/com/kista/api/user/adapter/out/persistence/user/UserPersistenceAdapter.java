package com.kista.api.user.adapter.out.persistence.user;

import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserConsent;
import com.kista.api.user.application.port.output.UserPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class UserPersistenceAdapter implements UserPort {

    private static final String ANONYMIZED_PREFIX = "deleted:"; // 비식별화한 kakao_id 접두사 — 카카오 ID는 숫자라 겹치지 않는다

    private final UserJpaRepository jpaRepository;
    private final UserConsentJpaRepository consentRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public Optional<User> findById(UUID id) {
        return jpaRepository.findById(id).map(UserEntity::toModel);
    }

    @Override
    public Optional<User> findByKakaoId(String kakaoId) {
        return jpaRepository.findByKakaoId(kakaoId).map(UserEntity::toModel);
    }

    @Override
    public User save(User user) {
        return jpaRepository.save(UserEntity.fromModel(user)).toModel();
    }

    @Override
    public List<User> findAllByStatus(UserStatus status) {
        return jpaRepository.findAllByStatus(status).stream().map(UserEntity::toModel).toList();
    }

    @Override
    public List<UUID> findIdsByStatus(UserStatus status) {
        return jpaRepository.findIdsByStatus(status);
    }

    @Override
    public Map<UserStatus, Long> countGroupByStatus() {
        // GROUP BY 프로젝션을 EnumMap으로 수집 — 결과에 없는 상태는 호출측 getOrDefault(0)로 처리
        Map<UserStatus, Long> result = new EnumMap<>(UserStatus.class);
        for (UserJpaRepository.StatusCountProjection p : jpaRepository.countGroupByStatus()) {
            result.put(p.getStatus(), p.getCount());
        }
        return result;
    }

    @Override
    public long lockAndCountActiveAdmins() {
        return jpaRepository.findByRoleAndStatusAndSignupPendingAtIsNullOrderById(UserRole.ADMIN, UserStatus.ACTIVE).size();
    }

    @Override
    public void delete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    @Override
    public List<UUID> findWithdrawnBefore(Instant before) {
        return jpaRepository.findWithdrawnBefore(before, ANONYMIZED_PREFIX + "%");
    }

    @Override
    public boolean anonymizeWithdrawn(UUID id) {
        return jpaRepository.anonymizeWithdrawn(id, ANONYMIZED_PREFIX + id) > 0;
    }

    @Override
    public boolean lock(UUID id) {
        return jpaRepository.lockById(id).isPresent();
    }

    @Override
    public boolean completeSignup(UUID id, UserStatus status) {
        return jpaRepository.completeSignup(id, status) > 0;
    }

    @Override
    public List<UUID> findSignupPendingBefore(Instant before) {
        return jpaRepository.findSignupPendingBefore(before);
    }

    @Override
    public boolean deleteSignupPending(UUID id) {
        return jpaRepository.deleteSignupPending(id) > 0;
    }

    @Override
    public List<UserConsent> findConsents(UUID userId) {
        return consentRepository.findByUserId(userId).stream().map(UserConsentEntity::toModel).toList();
    }

    @Override
    public void saveConsents(List<UserConsent> consents) {
        consentRepository.saveAll(consents.stream().map(UserConsentEntity::fromModel).toList());
    }

    @Override
    public void deleteConsents(UUID userId) {
        consentRepository.deleteByUserId(userId);
    }
}
