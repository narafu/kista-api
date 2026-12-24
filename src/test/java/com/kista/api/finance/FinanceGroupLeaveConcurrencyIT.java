package com.kista.api.finance;

import com.kista.api.finance.application.service.FinanceGroupService;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import com.kista.tradingcore.calendar.application.service.MarketCalendarRefreshService;
import com.kista.tradingcore.trading.application.service.support.TradingErrorReporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// 두 사람이 동시에 그룹을 떠나도 남은 사람 중 OWNER가 있어야 한다 — 커밋된 두 트랜잭션의 순서가 문제라 롤백 테스트로는 못 본다
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
@DisplayName("가계부 그룹 동시 이탈 (실 DB 커밋)")
class FinanceGroupLeaveConcurrencyIT {

    @MockitoBean MarketCalendarRefreshService marketCalendarRefreshService; // 기동 잡의 외부 호출 차단
    @MockitoBean TradingErrorReporter tradingErrorReporter;

    @Autowired JdbcTemplate jdbc;
    @Autowired FinanceGroupService groups;
    @Autowired PlatformTransactionManager transactionManager;

    private final List<UUID> users = new ArrayList<>();
    private UUID groupId;

    @AfterEach
    void cleanUp() {
        if (groupId != null) {
            jdbc.update("DELETE FROM finance.finance_group_invitations WHERE group_id = ?", groupId);
            jdbc.update("DELETE FROM finance.finance_group_members WHERE group_id = ?", groupId);
            jdbc.update("DELETE FROM finance.finance_groups WHERE id = ?", groupId);
        }
        users.forEach(id -> jdbc.update("DELETE FROM public.users WHERE id = ?", id));
    }

    @Test
    void 승계_예정자가_먼저_떠나는_중이면_OWNER_이탈은_기다렸다가_남은_사람에게_넘긴다() throws Exception {
        UUID owner = user();
        UUID successor = join(owner);
        UUID last = join(owner);

        CountDownLatch left = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 승계 예정자가 떠났지만 아직 커밋하지 않은 상태에서 OWNER가 떠난다
            Future<?> first = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
                groups.leaveGroup(groupId, successor, successor);
                left.countDown();
                await(commit);
            }));
            assertThat(left.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> second = pool.submit(() -> groups.leaveGroup(groupId, owner, owner));
            Thread.sleep(500); // 두 번째 이탈이 잠금(또는 승계 대상 선택)까지 진행할 시간
            commit.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(groups.listMembers(groupId, last)).singleElement()
                .extracting(FinanceGroupMember::role).isEqualTo(FinanceGroup.MemberRole.OWNER);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private UUID join(UUID owner) {
        UUID member = user();
        FinanceGroupInvitation invitation = groups.invite(groupId == null ? owner : groupId, owner, 24);
        groupId = invitation.groupId();
        groups.respondToInvitation(invitation.code(), member, FinanceGroupInvitation.Status.ACCEPTED);
        return member;
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO public.users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, 'ACTIVE', 'USER', now(), now())",
                id, "k_" + id);
        users.add(id);
        return id;
    }
}
