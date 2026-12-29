package com.kista.api.user.adapter.out.persistence.user;

import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// findPage — 상태·가입일 필터, keyset 두 번째 페이지, id tie-breaker, soft delete 제외
// 공유 테스트 DB에 다른 행이 있어도 깨지지 않도록 2031년 구간만 조회한다
@Import(UserSummaryAdapter.class)
@Execution(ExecutionMode.SAME_THREAD)
class UserSummaryAdapterDbTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired UserSummaryAdapter adapter;

    private static final KstDateRange WINDOW = KstDateRange.of(LocalDate.of(2031, 1, 1), LocalDate.of(2031, 12, 31));

    private UUID insertUser(UserStatus status, String createdAt, boolean deleted) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, kakao_id, status, role, created_at, updated_at, deleted_at) VALUES (?, ?, ?, 'USER', ?::timestamptz, now(), ?)",
                id, "kakao_" + id, status.name(), createdAt, deleted ? Timestamp.from(Instant.now()) : null);
        return id;
    }

    @Test
    void findPage_상태_필터와_소프트삭제_제외() {
        UUID pending = insertUser(UserStatus.PENDING, "2031-03-01T00:00:00Z", false);
        insertUser(UserStatus.ACTIVE, "2031-03-02T00:00:00Z", false);
        insertUser(UserStatus.PENDING, "2031-03-03T00:00:00Z", true); // 삭제 — 제외

        List<UserSummary> result = adapter.findPage(UserStatus.PENDING, WINDOW, null, 50);

        assertThat(result).extracting(UserSummary::id).containsExactly(pending);
    }

    @Test
    void findPage_마지막_접속_시각을_싣고_기록이_없으면_null() {
        UUID accessed = insertUser(UserStatus.ACTIVE, "2031-07-02T00:00:00Z", false);
        insertUser(UserStatus.ACTIVE, "2031-07-01T00:00:00Z", false);
        jdbc.update("UPDATE users SET last_accessed_at = '2031-07-03T00:00:00Z' WHERE id = ?", accessed);

        List<UserSummary> result = adapter.findPage(null, KstDateRange.of(LocalDate.of(2031, 7, 1), LocalDate.of(2031, 7, 31)), null, 50);

        assertThat(result).extracting(UserSummary::lastAccessedAt).containsExactly(Instant.parse("2031-07-03T00:00:00Z"), null);
    }

    @Test
    void findPage_가입일_구간은_KST_양끝_포함() {
        insertUser(UserStatus.ACTIVE, "2031-04-30T14:59:59Z", false); // 5/1 00:00 KST 직전 — 제외
        UUID start = insertUser(UserStatus.ACTIVE, "2031-04-30T15:00:00Z", false); // 5/1 00:00 KST — 포함
        UUID end = insertUser(UserStatus.ACTIVE, "2031-05-02T14:59:59Z", false);   // 5/2 23:59:59 KST — 포함
        insertUser(UserStatus.ACTIVE, "2031-05-02T15:00:00Z", false);             // 5/3 00:00 KST — 제외

        List<UserSummary> result = adapter.findPage(null, KstDateRange.of(LocalDate.of(2031, 5, 1), LocalDate.of(2031, 5, 2)), null, 50);

        assertThat(result).extracting(UserSummary::id).containsExactly(end, start);
    }

    @Test
    void findPage_keyset_두번째_페이지와_id_tie_breaker() {
        UUID a = insertUser(UserStatus.ACTIVE, "2031-06-01T00:00:00.123456Z", false);
        UUID b = insertUser(UserStatus.ACTIVE, "2031-06-01T00:00:00.123456Z", false); // 동률
        UUID older = insertUser(UserStatus.ACTIVE, "2031-05-31T00:00:00Z", false);

        List<UserSummary> first = adapter.findPage(null, WINDOW, null, 2);
        UserSummary last = first.getLast();
        List<UserSummary> second = adapter.findPage(null, WINDOW, new InstantKeyset(last.createdAt(), last.id()), 2);

        // PG uuid 정렬은 부호 없는 바이트 순이라 문자열 비교로 기대값을 만든다
        UUID hi = a.toString().compareTo(b.toString()) > 0 ? a : b;
        assertThat(first).extracting(UserSummary::id).startsWith(hi).containsExactlyInAnyOrder(a, b);
        assertThat(second).extracting(UserSummary::id).containsExactly(older);
    }
}
