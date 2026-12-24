package com.kista.api.user.adapter.out.persistence.user;

import com.kista.api.user.domain.model.ConsentItem;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserConsent;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.shared.support.DataJpaTestBase;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 동의 전 신규의 저장·전환·삭제 조건과 동의 기록
@Import(UserPersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD)
class SignupPendingPersistenceTest extends DataJpaTestBase {

    private static final Instant SIGNED_UP = Instant.parse("2020-01-01T00:00:00Z"); // 다른 행과 섞이지 않게 먼 과거

    @Autowired UserPersistenceAdapter adapter;
    @Autowired EntityManager em;

    @Test
    void 가입_신청을_마치면_상태가_바뀌고_두_번째_호출은_바꾸지_않는다() {
        UUID id = save(UserRole.USER, SIGNED_UP);
        assertThat(adapter.findByIdOrThrow(id).signupPending()).isTrue(); // 동의 처리처럼 전환 전에 먼저 읽어 둔다

        assertThat(adapter.completeSignup(id, UserStatus.ACTIVE)).isTrue();
        User completed = adapter.findByIdOrThrow(id); // 커밋 뒤 알림 리스너가 같은 영속성 컨텍스트에서 읽으므로 최신이어야 한다
        assertThat(completed.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(completed.signupPending()).isFalse();

        assertThat(adapter.completeSignup(id, UserStatus.PENDING)).isFalse();
        assertThat(adapter.findByIdOrThrow(id).status()).isEqualTo(UserStatus.ACTIVE);
    }

    // 동의 전에 읽어 둔 User를 나중에 저장해도 동의 전 상태로 되돌아가지 않는다
    @Test
    void 저장은_동의_전_시각을_바꾸지_않는다() {
        UUID id = save(UserRole.USER, SIGNED_UP);
        User stale = adapter.findByIdOrThrow(id);
        adapter.completeSignup(id, UserStatus.ACTIVE);

        adapter.save(stale.withNickname("새 이름"));
        em.flush();
        em.clear();

        User found = adapter.findByIdOrThrow(id);
        assertThat(found.nickname()).isEqualTo("새 이름");
        assertThat(found.signupPending()).isFalse();
    }

    @Test
    void 정리_대상은_기한이_지난_일반_신규만이다() {
        UUID expired = save(UserRole.USER, SIGNED_UP);
        UUID admin = save(UserRole.ADMIN, SIGNED_UP);
        UUID recent = save(UserRole.USER, SIGNED_UP.plus(Duration.ofDays(1)));
        UUID member = save(UserRole.USER, null);

        assertThat(adapter.findSignupPendingBefore(SIGNED_UP.plus(Duration.ofDays(1)))).contains(expired).doesNotContain(admin, recent, member);
    }

    @Test
    void 동의_전_신규만_하드_삭제한다() {
        UUID newcomer = save(UserRole.USER, SIGNED_UP);
        UUID member = save(UserRole.USER, null);

        assertThat(adapter.deleteSignupPending(newcomer)).isTrue();
        assertThat(adapter.deleteSignupPending(member)).isFalse();
        assertThat(adapter.findById(newcomer)).isEmpty();
        assertThat(adapter.findById(member)).isPresent();
    }

    // 코드가 틀려도 동의한 회원 행은 DB가 지키는 마지막 안전장치
    @Test
    void 동의_기록이_있으면_DB가_삭제를_막는다() {
        UUID id = save(UserRole.USER, SIGNED_UP);
        adapter.saveConsents(List.of(new UserConsent(id, "v1", ConsentItem.TERMS, SIGNED_UP)));

        assertThatThrownBy(() -> adapter.deleteSignupPending(id)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 동의_기록을_저장하고_읽고_지운다() {
        UUID id = save(UserRole.USER, null);
        UserConsent consent = new UserConsent(id, "v1", ConsentItem.AGE_OVER_14, SIGNED_UP);
        adapter.saveConsents(List.of(consent));

        assertThat(adapter.findConsents(id)).containsExactly(consent);
        adapter.deleteConsents(id);
        em.clear();
        assertThat(adapter.findConsents(id)).isEmpty();
    }

    private UUID save(UserRole role, Instant signupPendingAt) {
        UUID id = UUID.randomUUID();
        adapter.save(new User(id, "kakao-" + id, "닉네임", UserStatus.PENDING, role, null, null, null, null, User.DEFAULT_CHANNEL, signupPendingAt));
        em.flush();
        em.clear();
        return id;
    }
}
