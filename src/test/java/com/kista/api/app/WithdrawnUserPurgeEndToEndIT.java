package com.kista.api.app;

import com.kista.api.user.application.service.WithdrawnUserPurger;
import com.kista.shared.kernel.WithdrawnUserPurgeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 탈퇴 30일 뒤 개인정보 정리 — 비식별화부터 가계부·매매 리스너의 커밋까지 실 컨텍스트·실 DB로 잠근다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class WithdrawnUserPurgeEndToEndIT {

    @Autowired WithdrawnUserPurger purger;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbc;

    private final UUID withdrawn = UUID.randomUUID(); // 탈퇴 사용자
    private final UUID active = UUID.randomUUID();    // 같은 그룹에 있던 활성 사용자
    private final UUID groupId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.update("INSERT INTO public.users (id, kakao_id, nickname, status, role, deleted_at) VALUES (?, ?, '탈퇴자', 'ACTIVE', 'USER', now() - interval '31 days')", withdrawn, "k-" + withdrawn);
        jdbc.update("INSERT INTO public.users (id, kakao_id, nickname, status, role) VALUES (?, ?, '활성', 'ACTIVE', 'USER')", active, "k-" + active);
        jdbc.update("INSERT INTO finance.finance_groups (id) VALUES (?)", groupId);
    }

    @AfterEach
    void tearDown() {
        for (UUID user : List.of(withdrawn, active)) {
            jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + user + "%");
            jdbc.update("DELETE FROM trading.strategy WHERE account_id IN (SELECT id FROM trading.accounts WHERE user_id = ?)", user);
            jdbc.update("DELETE FROM trading.accounts WHERE user_id = ?", user);
            jdbc.update("DELETE FROM finance.finance_group_invitations WHERE invited_by = ?", user);
            jdbc.update("DELETE FROM finance.finance_monthly_closings WHERE user_id = ?", user);
            jdbc.update("DELETE FROM finance.finance_asset_snapshots WHERE user_id = ?", user);
            jdbc.update("DELETE FROM finance.finance_transactions WHERE user_id = ?", user);
        }
        // 다른 사용자의 자산 기록이 참조하므로 두 사용자의 기록을 모두 지운 뒤 지운다
        jdbc.update("DELETE FROM finance.finance_accounts WHERE user_id IN (?, ?)", withdrawn, active);
        jdbc.update("DELETE FROM finance.finance_categories WHERE parent_id IS NOT NULL AND user_id IN (?, ?)", withdrawn, active);
        jdbc.update("DELETE FROM finance.finance_categories WHERE user_id IN (?, ?)", withdrawn, active);
        jdbc.update("DELETE FROM finance.finance_groups WHERE id = ?", groupId);
        jdbc.update("DELETE FROM public.users WHERE id IN (?, ?)", withdrawn, active);
    }

    @Test
    void 탈퇴자의_개인정보만_지우고_매매_기록과_남의_데이터는_남긴다() {
        // 지워질 것 — 탈퇴자의 소프트 삭제된 카테고리(상위·하위), 거래, 자산, 계좌
        UUID parent = category(withdrawn, null, true);
        UUID child = category(withdrawn, parent, true);
        UUID transaction = transaction(withdrawn, child, true);
        UUID account = financeAccount(withdrawn, true);
        UUID snapshot = snapshot(withdrawn, child, account, true);
        // 남을 것 — 활성 사용자의 기록이 참조하는 카테고리·계좌, 활성 사용자가 지운 행
        UUID referencedCategory = category(withdrawn, null, true);
        UUID referencedAccount = financeAccount(withdrawn, true);
        UUID othersSnapshot = snapshot(active, referencedCategory, referencedAccount, false);
        UUID othersDeletedTransaction = transaction(active, referencedCategory, true);
        // OWNER가 넘겨받은 카테고리는 입력자가 활성 사용자로 바뀌어 있다
        UUID handedOver = category(active, null, true);
        UUID sent = invitation(withdrawn, null), received = invitation(active, withdrawn), unrelated = invitation(active, null);
        jdbc.update("INSERT INTO finance.finance_monthly_closings (user_id, month) VALUES (?, '2026-10')", withdrawn);
        jdbc.update("INSERT INTO finance.finance_monthly_closings (group_id, user_id, month) VALUES (?, ?, '2026-10')", groupId, withdrawn);
        UUID deletedAccount = tradingAccount(withdrawn, true), activeAccount = tradingAccount(active, false), othersDeletedAccount = tradingAccount(active, true);
        UUID strategy = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, deleted_at) VALUES (?, ?, 'INFINITE', 'SOXL', 'PAUSED', now())", strategy, deletedAccount);

        assertThat(purger.findTargets()).contains(withdrawn).doesNotContain(active);
        purger.purge(withdrawn);

        assertThat(purger.findTargets()).doesNotContain(withdrawn);
        assertThat(jdbc.queryForObject("SELECT nickname FROM public.users WHERE id = ?", String.class, withdrawn)).isNull();
        assertThat(jdbc.queryForObject("SELECT nickname FROM public.users WHERE id = ?", String.class, active)).isEqualTo("활성");
        assertThat(ids("finance.finance_categories", parent, child, referencedCategory, handedOver)).containsExactlyInAnyOrder(referencedCategory, handedOver);
        assertThat(ids("finance.finance_transactions", transaction, othersDeletedTransaction)).containsExactly(othersDeletedTransaction);
        assertThat(ids("finance.finance_asset_snapshots", snapshot, othersSnapshot)).containsExactly(othersSnapshot);
        assertThat(ids("finance.finance_accounts", account, referencedAccount)).containsExactly(referencedAccount);
        // 남긴 계좌도 계좌번호·명의·메모는 비운다
        assertThat(jdbc.queryForMap("SELECT account_no, account_no_hash, owner, memo FROM finance.finance_accounts WHERE id = ?", referencedAccount).values()).containsOnlyNulls();
        assertThat(ids("finance.finance_group_invitations", sent, received, unrelated)).containsExactly(unrelated);
        assertThat(jdbc.queryForList("SELECT group_id FROM finance.finance_monthly_closings WHERE user_id = ?", UUID.class, withdrawn)).containsExactly(groupId);
        // 매매 — 별칭만 바뀌고 행은 남는다
        assertThat(nickname(deletedAccount)).isEqualTo("삭제된 계좌");
        assertThat(nickname(activeAccount)).isEqualTo("내 계좌");
        assertThat(nickname(othersDeletedAccount)).isEqualTo("내 계좌");
        assertThat(ids("trading.strategy", strategy)).containsExactly(strategy);
        assertThat(pendingPublications()).isZero(); // 리스너가 모두 완료됐다
    }

    @Test
    void 이벤트가_다시_와도_결과가_같다() {
        UUID account = tradingAccount(withdrawn, true);
        purger.purge(withdrawn);

        transactionTemplate.executeWithoutResult(status -> eventPublisher.publishEvent(new WithdrawnUserPurgeEvent(withdrawn)));

        assertThat(nickname(account)).isEqualTo("삭제된 계좌");
        assertThat(pendingPublications()).isZero();
    }

    // 탈퇴 때 정리(UserDeletedEvent)가 끝나지 않아 살아 있는 행이 남은 사용자도 이번에 마저 지운다
    @Test
    void 탈퇴_정리가_끝나지_않은_데이터도_지운다() {
        UUID category = category(withdrawn, null, false);
        UUID financeAccount = financeAccount(withdrawn, false);
        UUID snapshot = snapshot(withdrawn, category, financeAccount, false);
        UUID account = tradingAccount(withdrawn, false);

        purger.purge(withdrawn);

        assertThat(ids("finance.finance_categories", category)).isEmpty();
        assertThat(ids("finance.finance_accounts", financeAccount)).isEmpty();
        assertThat(ids("finance.finance_asset_snapshots", snapshot)).isEmpty();
        assertThat(nickname(account)).isEqualTo("삭제된 계좌");
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM trading.accounts WHERE id = ?", Boolean.class, account)).isTrue();
    }

    @Test
    void 활성_사용자_id로_부르면_아무것도_지우지_않는다() {
        UUID invitation = invitation(active, null);
        UUID deletedCategory = category(active, null, true);

        purger.purge(active);

        assertThat(ids("finance.finance_group_invitations", invitation)).containsExactly(invitation);
        assertThat(ids("finance.finance_categories", deletedCategory)).containsExactly(deletedCategory);
    }

    private UUID category(UUID user, UUID parent, boolean deleted) {
        return insert("INSERT INTO finance.finance_categories (id, user_id, parent_id, type, name, deleted_at) VALUES (?, ?, ?, 'CONSUMPTION', 'c', " + deletedAt(deleted) + ")", user, parent);
    }

    private UUID financeAccount(UUID user, boolean deleted) {
        return insert("INSERT INTO finance.finance_accounts (id, user_id, account_type, name, account_no, account_no_hash, owner, memo, deleted_at) "
                + "VALUES (?, ?, 'BANK', '통장', 'enc', 'hash', '홍길동', '메모', " + deletedAt(deleted) + ")", user);
    }

    private UUID transaction(UUID user, UUID category, boolean deleted) {
        return insert("INSERT INTO finance.finance_transactions (id, user_id, category_id, transaction_date, amount, deleted_at) VALUES (?, ?, ?, '2026-10-01', 1, " + deletedAt(deleted) + ")", user, category);
    }

    private UUID snapshot(UUID user, UUID category, UUID account, boolean deleted) {
        return insert("INSERT INTO finance.finance_asset_snapshots (id, user_id, category_id, account_id, entry_date, asset_class, market, amount, deleted_at) "
                + "VALUES (?, ?, ?, ?, '2026-10-01', 'CASH', 'DOMESTIC', 1, " + deletedAt(deleted) + ")", user, category, account);
    }

    private UUID invitation(UUID inviter, UUID invitee) {
        return insert("INSERT INTO finance.finance_group_invitations (id, invited_by, invitee_user_id, group_id, code, expires_at) VALUES (?, ?, ?, ?, left(gen_random_uuid()::text, 16), now() + interval '1 day')",
                inviter, invitee, groupId);
    }

    private UUID tradingAccount(UUID user, boolean deleted) {
        return insert("INSERT INTO trading.accounts (id, user_id, nickname, broker, deleted_at) VALUES (?, ?, '내 계좌', 'MOCK', " + deletedAt(deleted) + ")", user);
    }

    private static String deletedAt(boolean deleted) {
        return deleted ? "now()" : "NULL";
    }

    // 첫 바인딩은 새 id, 나머지는 args 순서
    private UUID insert(String sql, Object... args) {
        UUID id = UUID.randomUUID();
        Object[] all = new Object[args.length + 1];
        all[0] = id;
        System.arraycopy(args, 0, all, 1, args.length);
        jdbc.update(sql, all);
        return id;
    }

    private List<UUID> ids(String table, UUID... candidates) {
        return jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ANY (?)", UUID.class, (Object) candidates);
    }

    private String nickname(UUID accountId) {
        return jdbc.queryForObject("SELECT nickname FROM trading.accounts WHERE id = ?", String.class, accountId);
    }

    private long pendingPublications() {
        return jdbc.queryForObject("SELECT count(*) FROM public.event_publication WHERE serialized_event LIKE ?", Long.class, "%" + withdrawn + "%");
    }
}
