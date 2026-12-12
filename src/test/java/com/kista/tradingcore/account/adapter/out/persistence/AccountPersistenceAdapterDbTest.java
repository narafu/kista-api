package com.kista.tradingcore.account.adapter.out.persistence;

import com.kista.shared.kernel.Broker;
import com.kista.shared.platform.crypto.AccountNoHasher;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.account.domain.model.AccountPageQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;

// V10 — account_no NULL 허용·api_key_expires_at·앱키 해시가 기존 unique 인덱스를 재사용하는지 실 DB로 확인
@Import({AccountPersistenceAdapter.class, AccountNoHasher.class})
@Execution(ExecutionMode.SAME_THREAD)
class AccountPersistenceAdapterDbTest extends DataJpaTestBase {

    @Autowired AccountPersistenceAdapter adapter;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;

    @Test
    void meritzAccountRoundTripsAndDuplicateAccessKeyIsRejectedByIndex() {
        UUID userId = UUID.randomUUID();
        Instant expiresAt = Instant.parse("2027-10-17T00:00:00Z");
        Account saved = adapter.save(anAccount()
                .id(null)
                .userId(userId)
                .nickname("메리츠")
                .accountNo(null)
                .appKey("dup-ak")
                .secretKey("sk")
                .broker(Broker.MERITZ)
                .apiKeyExpiresAt(expiresAt)
                .build());
        em.flush();
        em.clear();

        Account loaded = adapter.findById(saved.id()).orElseThrow();
        assertThat(loaded.accountNo()).isNull();
        assertThat(loaded.apiKeyExpiresAt()).isEqualTo(expiresAt);
        assertThat(adapter.existsByDedupeKey("dup-ak")).isTrue();

        // save는 INSERT를 flush까지 미루므로 같은 람다 안에서 flush해야 unique 위반이 드러난다(EntityManager flush는 Hibernate 예외 그대로)
        assertThatThrownBy(() -> {
            adapter.save(anAccount()
                    .id(null)
                    .nickname("메리츠2")
                    .accountNo(null)
                    .appKey("dup-ak")
                    .secretKey("sk2")
                    .broker(Broker.MERITZ)
                    .build());
            em.flush();
        }).isInstanceOf(PersistenceException.class).hasMessageContaining("uq_accounts_account_no_hash");
    }

    // 컨버터 적용 증명 — 컬럼 원문은 평문이 아니고, 어댑터로 읽으면 평문이 복원된다
    @Test
    void credentialsAreEncryptedAtRestAndDecryptedOnRead() {
        Account saved = adapter.save(anAccount()
                .id(null)
                .nickname("TOSS")
                .accountNo("74420614-01")
                .appKey("plain-app")
                .secretKey("plain-secret")
                .build());
        em.flush();
        em.clear();

        var raw = jdbc.queryForMap("SELECT account_no, app_key, secret_key FROM trading.accounts WHERE id = ?", saved.id());
        assertThat(raw.values()).noneMatch(v -> v.toString().contains("74420614") || v.toString().contains("plain-"));

        Account loaded = adapter.findById(saved.id()).orElseThrow();
        assertThat(loaded.accountNo()).isEqualTo("74420614-01");
        assertThat(loaded.appKey()).isEqualTo("plain-app");
        assertThat(loaded.secretKey()).isEqualTo("plain-secret");
    }

    // 11 T6 — 계좌 삭제·탈퇴 삭제 모두 자격증명(계좌번호·키·시크릿·해시)을 비운다. 삭제 행은 @SQLRestriction에 가려져 SQL로 읽는다
    @Test
    void deleteAndDeleteByUserIdClearCredentials() {
        UUID userId = UUID.randomUUID();
        UUID single = adapter.save(anAccount()
                .id(null)
                .nickname("TOSS")
                .accountNo("111-01")
                .appKey("ak-1")
                .secretKey("sk-1")
                .brokerAccountCode("1")
                .build()).id();
        UUID byUser = adapter.save(anAccount()
                .id(null)
                .userId(userId)
                .nickname("TOSS")
                .accountNo("222-01")
                .appKey("ak-2")
                .secretKey("sk-2")
                .brokerAccountCode("2")
                .build()).id();
        em.flush();

        adapter.delete(single);
        adapter.deleteByUserId(userId);
        em.clear();

        for (UUID id : new UUID[]{single, byUser}) {
            var row = jdbc.queryForMap("SELECT account_no, app_key, secret_key, account_no_hash, broker_account_code, deleted_at FROM trading.accounts WHERE id = ?", id);
            assertThat(row.get("deleted_at")).isNotNull();
            assertThat(row.get("account_no")).isNull();
            assertThat(row.get("app_key")).isNull();
            assertThat(row.get("secret_key")).isNull();
            assertThat(row.get("account_no_hash")).isNull();
            assertThat(row.get("broker_account_code")).isNotNull(); // 자격증명이 아닌 보조 식별자는 남긴다
        }
    }

    // created_at을 지정해 계좌 삽입 — keyset 경계·동률 검증용
    private UUID insertAccountAt(UUID userId, String broker, String createdAt, boolean deleted) {
        // 자격증명은 AES 컨버터가 필요해 어댑터로 저장한 뒤 시각·삭제 컬럼만 SQL로 덮어쓴다
        String key = UUID.randomUUID().toString();
        UUID id = adapter.save(anAccount()
                .id(null)
                .userId(userId)
                .nickname("n")
                .accountNo("acc-" + key)
                .appKey(key)
                .secretKey("s")
                .broker(Broker.valueOf(broker))
                .build()).id();
        em.flush();
        jdbc.update("UPDATE trading.accounts SET created_at = ?::timestamptz, deleted_at = ? WHERE id = ?",
                createdAt, deleted ? java.sql.Timestamp.from(Instant.now()) : null, id);
        em.clear();
        return id;
    }

    private void insertStrategy(UUID accountId, String type, String ticker, boolean deleted) {
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_seed_type, created_at, updated_at, deleted_at) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', 'NONE', now(), now(), ?)",
                UUID.randomUUID(), accountId, type, ticker, deleted ? java.sql.Timestamp.from(Instant.now()) : null);
    }

    @Test
    void findPage_필터_소프트삭제_keyset_tie_breaker() {
        UUID owner = UUID.randomUUID();
        UUID a = insertAccountAt(owner, "TOSS", "2026-05-10T00:00:00.123456Z", false);
        UUID b = insertAccountAt(owner, "TOSS", "2026-05-10T00:00:00.123456Z", false); // 동률
        UUID older = insertAccountAt(owner, "MERITZ", "2026-05-09T00:00:00Z", false);
        insertAccountAt(owner, "TOSS", "2026-05-11T00:00:00Z", true);                   // 삭제 — 제외
        insertAccountAt(UUID.randomUUID(), "TOSS", "2026-05-08T00:00:00Z", false);       // 다른 소유자

        var first = adapter.findPage(new AccountPageQuery(owner, null, null, null, null, null, null, 2));
        Account last = first.getLast();
        var second = adapter.findPage(new AccountPageQuery(owner, null, null, null, null, last.createdAt(), last.id(), 2));
        var tossOnly = adapter.findPage(new AccountPageQuery(owner, Broker.TOSS, null, null, null, null, null, null));

        UUID hi = a.toString().compareTo(b.toString()) > 0 ? a : b;
        assertThat(first).extracting(Account::id).startsWith(hi).containsExactlyInAnyOrder(a, b);
        assertThat(second).extracting(Account::id).containsExactly(older);
        assertThat(tossOnly).extracting(Account::id).containsExactlyInAnyOrder(a, b);
    }

    @Test
    void findPage_strategyType은_삭제되지_않은_해당_종류_전략을_가진_계좌만() {
        UUID owner = UUID.randomUUID();
        UUID withInfinite = insertAccountAt(owner, "TOSS", "2026-05-10T00:00:00Z", false);
        UUID withDeletedInfinite = insertAccountAt(owner, "TOSS", "2026-05-10T01:00:00Z", false);
        UUID withVr = insertAccountAt(owner, "TOSS", "2026-05-10T02:00:00Z", false);
        insertStrategy(withInfinite, "INFINITE", "SOXL", false);
        insertStrategy(withDeletedInfinite, "INFINITE", "SOXL", true);
        insertStrategy(withVr, "VR", "TQQQ", false);

        var result = adapter.findPage(new AccountPageQuery(owner, null, StrategyType.INFINITE, null, null, null, null, null));

        assertThat(result).extracting(Account::id).containsExactly(withInfinite);
    }

    @Test
    void findPage_생성_구간은_from_포함_to_미포함() {
        UUID owner = UUID.randomUUID();
        insertAccountAt(owner, "TOSS", "2026-05-09T23:59:59Z", false);
        UUID in = insertAccountAt(owner, "TOSS", "2026-05-10T00:00:00Z", false);
        insertAccountAt(owner, "TOSS", "2026-05-11T00:00:00Z", false);

        var result = adapter.findPage(new AccountPageQuery(owner, null, null,
                Instant.parse("2026-05-10T00:00:00Z"), Instant.parse("2026-05-11T00:00:00Z"), null, null, null));

        assertThat(result).extracting(Account::id).containsExactly(in);
    }
}
