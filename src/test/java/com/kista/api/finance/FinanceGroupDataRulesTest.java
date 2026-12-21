package com.kista.api.finance;

import com.kista.api.finance.domain.model.RestoreBlockedException;
import com.kista.api.finance.application.service.AssetSnapshotQueryService;
import com.kista.api.finance.application.service.AssetSnapshotService;
import com.kista.api.finance.application.service.FinanceFlowQueryService;
import com.kista.api.finance.application.service.FinanceAccountService;
import com.kista.api.finance.application.service.FinanceBudgetService;
import com.kista.api.finance.application.service.FinanceCategoryService;
import com.kista.api.finance.application.service.FinanceGroupService;
import com.kista.api.finance.application.service.FinanceTransactionService;
import com.kista.api.finance.application.service.FinanceUserDataEraseService;
import com.kista.api.finance.application.service.MonthlyClosingService;
import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshotAggregates;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAccountCommand;
import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceBudgetCommand;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryCommand;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.FinanceTransactionListFilter;
import com.kista.api.finance.domain.model.FinanceTransactionSort;
import com.kista.api.finance.domain.model.FlowPeriod;
import com.kista.api.finance.domain.model.Market;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarRefreshPort;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 그룹 데이터 규칙을 실제 서비스·실 DB로 잠근다(트랜잭션 롤백) — 2026-12-21 가계부 검토 L3·L6·L7·L9·L11·L12·L18·L22.
// 카테고리 하위 트리·그룹 가입·이탈·탈퇴처럼 여러 서비스와 쿼리가 맞물리는 경로라 mock으로는 고정되지 않는다.
// @MockitoBean 구성은 FinanceLedgerRulesTest·ApplicationContextLoadTest와 같게 둬 컨텍스트 캐시를 함께 쓴다.
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
@DisplayName("가계부 그룹 데이터 규칙 (실 DB)")
class FinanceGroupDataRulesTest {

    static final LocalDate NOV = LocalDate.of(2025, 11, 10);
    static final FlowPeriod NOV_PERIOD = new FlowPeriod(YearMonth.of(2025, 11), FlowPeriod.Mode.MONTHLY);

    @MockitoBean MarketCalendarRefreshPort marketCalendarRefreshPort; // 기동 잡의 외부 호출 차단
    @MockitoBean TradingErrorReportPort tradingErrorReportPort;

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired FinanceTransactionService transactions;
    @Autowired FinanceFlowQueryService flows;
    @Autowired AssetSnapshotQueryService assetQueries;
    @Autowired FinanceGroupService groups;
    @Autowired FinanceCategoryService categories;
    @Autowired MonthlyClosingService closings;
    @Autowired AssetSnapshotService assets;
    @Autowired FinanceAccountService accounts;
    @Autowired FinanceBudgetService budgets;
    @Autowired FinanceUserDataEraseService erase;

    UUID a;
    UUID b;

    @BeforeEach
    void users() {
        a = user();
        b = user();
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, 'ACTIVE', 'USER', now(), now())",
                id, "k_" + id);
        return id;
    }

    // owner가 초대하고 member가 수락해 owner·member 두 사람 그룹을 만든다
    private UUID groupOf(UUID owner, UUID member) {
        FinanceGroupInvitation invitation = groups.invite(owner, owner, 24);
        groups.respondToInvitation(invitation.code(), member, FinanceGroupInvitation.Status.ACCEPTED);
        return invitation.groupId();
    }

    private long novExpense(UUID user) {
        em.flush();
        return flows.summary(user, FinanceCategory.Type.EXPENSE, NOV_PERIOD).total();
    }

    private FinanceCategory category(UUID user, boolean share, UUID parentId, String name) {
        return categories.create(user, share, new FinanceCategoryCommand(parentId, FinanceCategory.Type.EXPENSE, name, 10));
    }

    private boolean deleted(UUID categoryId) {
        em.flush();
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM finance.finance_categories WHERE id = ?",
                Boolean.class, categoryId));
    }

    // 하위 소유 강제 이전에 만들어진 데이터 — 서비스로는 더 만들 수 없어 SQL로 넣는다
    private UUID legacyChild(UUID ownerUserId, UUID ownerGroupId, UUID parentId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO finance.finance_categories (id, group_id, parent_id, user_id, type, name, sort_order, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, 'EXPENSE', ?, 10, now(), now())", id, ownerGroupId, parentId, ownerUserId, name);
        return id;
    }

    // ----- L6: 하위 트리는 부모와 같은 장부, 연쇄 변경은 같은 장부 하위만 -----

    @Test
    void L6_그룹_부모_아래에는_그룹_하위만_개인_부모_아래에는_본인_하위만_만든다() {
        UUID g = groupOf(a, b);
        FinanceCategory groupParent = category(a, true, null, "공동생활");
        FinanceCategory aPersonal = category(a, false, null, "A개인");

        assertThatThrownBy(() -> category(b, false, groupParent.id(), "B커피")).isInstanceOf(IllegalArgumentException.class);
        assertThat(category(b, true, groupParent.id(), "외식").groupId()).isEqualTo(g);
        assertThatThrownBy(() -> category(a, true, aPersonal.id(), "공유하위")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> category(b, false, aPersonal.id(), "남의하위")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void L6_다른_그룹원이_만든_하위가_있으면_공유_해제를_409로_막아_그_사람_합계가_지켜진다() {
        groupOf(a, b);
        FinanceCategory parent = category(a, true, null, "공동생활");
        FinanceCategory child = category(b, true, parent.id(), "외식");
        transactions.create(b, true, new FinanceTransactionCommand(child.id(), NOV, 30_000, "r"));

        assertThatThrownBy(() -> categories.unshare(parent.id(), a)).isInstanceOf(FinanceCategory.SubtreeConflictException.class)
                .hasMessageContaining("외식");
        assertThat(novExpense(b)).isEqualTo(30_000);
    }

    @Test
    void L6_그룹_부모_삭제는_같은_그룹_하위는_누가_만들었든_함께_지우고_다른_장부_하위가_섞이면_409() {
        groupOf(a, b);
        FinanceCategory parent = category(a, true, null, "공동식비");
        FinanceCategory groupChild = category(b, true, parent.id(), "외식");
        UUID bPersonalChild = legacyChild(b, null, parent.id(), "B커피"); // 하위 소유 강제 이전 데이터

        assertThatThrownBy(() -> categories.delete(parent.id(), a)).isInstanceOf(FinanceCategory.SubtreeConflictException.class)
                .hasMessageContaining("B커피");
        assertThat(deleted(bPersonalChild)).isFalse();

        jdbc.update("DELETE FROM finance.finance_categories WHERE id = ?", bPersonalChild);
        categories.delete(parent.id(), a);
        assertThat(deleted(parent.id())).isTrue();
        assertThat(deleted(groupChild.id())).isTrue();
        assertThatCode(() -> categories.restore(parent.id(), b)).doesNotThrowAnyException(); // 함께 지운 그룹 하위도 복구
        assertThat(deleted(groupChild.id())).isFalse();
    }

    @Test
    void L6_관리자_시스템_카테고리_삭제는_사용자_하위가_있으면_409이고_시스템_하위만_연쇄한다() {
        FinanceCategory systemRoot = categories.createSystem(new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "시스템루트" + a.toString().substring(0, 8), 99));
        FinanceCategory systemChild = categories.createSystem(new FinanceCategoryCommand(systemRoot.id(), FinanceCategory.Type.EXPENSE, "시스템하위", 1));
        FinanceCategory userChild = category(a, false, systemRoot.id(), "내하위");

        assertThatThrownBy(() -> categories.deleteSystem(systemRoot.id())).isInstanceOf(FinanceCategory.SubtreeConflictException.class)
                .hasMessageContaining("내하위");
        assertThat(deleted(systemChild.id())).isFalse();

        categories.delete(userChild.id(), a);
        categories.deleteSystem(systemRoot.id());
        assertThat(deleted(systemChild.id())).isTrue();
    }

    @Test
    void L6_공유_전환은_삭제된_하위를_옮기지_않고_그_하위는_장부가_달라_복구되지_않는다() {
        groupOf(a, b);
        FinanceCategory root = category(a, false, null, "내식비");
        FinanceCategory kept = category(a, false, root.id(), "점심");
        FinanceCategory removed = category(a, false, root.id(), "야식");
        categories.delete(removed.id(), a);

        categories.shareToGroup(root.id(), a);
        em.flush();
        em.clear();

        assertThat(jdbc.queryForObject("SELECT group_id IS NOT NULL FROM finance.finance_categories WHERE id = ?", Boolean.class, kept.id())).isTrue();
        assertThat(jdbc.queryForObject("SELECT group_id IS NULL FROM finance.finance_categories WHERE id = ?", Boolean.class, removed.id())).isTrue();
        assertThatThrownBy(() -> categories.restore(removed.id(), a)).isInstanceOf(RestoreBlockedException.class)
                .hasMessageContaining("공유 상태");
    }

    // ----- L7: 공유 전환·해제의 이름 충돌은 409 -----

    @Test
    void L7_공유_전환_해제의_이름_충돌은_겹친_이름을_담은_409() {
        groupOf(a, b);
        category(b, true, null, "식비X");
        FinanceCategory mine = category(a, false, null, "식비X");

        assertThatThrownBy(() -> categories.shareToGroup(mine.id(), a)).isInstanceOf(FinanceCategory.DuplicateNameException.class)
                .hasMessage("이미 같은 이름의 카테고리가 있습니다: 식비X");

        FinanceCategory shared = category(a, true, null, "기타Y");
        category(a, false, null, "기타Y");
        assertThatThrownBy(() -> categories.unshare(shared.id(), b)).isInstanceOf(FinanceCategory.DuplicateNameException.class)
                .hasMessageContaining("기타Y");
    }

    // ----- L9: 삭제된 카테고리의 거래도 집계에 남는다 -----

    @Test
    void L9_마감된_달의_카테고리를_지워도_그_달_소비_합계가_그대로다() {
        FinanceCategory dining = category(a, false, null, "외식");
        FinanceCategory late = category(a, false, dining.id(), "야식");
        transactions.create(a, false, new FinanceTransactionCommand(late.id(), NOV, 30_000, "r"));
        closings.setCompleted(a, "2025-11", true);
        assertThat(novExpense(a)).isEqualTo(30_000);

        categories.delete(dining.id(), a);
        em.flush();
        em.clear();

        assertThat(novExpense(a)).isEqualTo(30_000);
        assertThat(flows.trend(a, FinanceCategory.Type.EXPENSE, NOV_PERIOD, 1).getFirst().amount()).isEqualTo(30_000);
        // 소비 유형 목록에도 남아 합계와 목록이 맞는다
        assertThat(transactions.list(a, new FinanceTransactionListFilter(null, null, FinanceCategory.Type.EXPENSE, null, null, null),
                FinanceTransactionSort.DEFAULT, new PageQuery(null, 10)).items()).hasSize(1);
    }

    // ----- L22: 사용자 자산 루트도 카테고리 내역에 든다 -----

    @Test
    void L22_사용자_자산_루트도_카테고리_내역에_들어_합계가_총자산과_같다() {
        FinanceCategory root = categories.create(a, false, new FinanceCategoryCommand(null, FinanceCategory.Type.ASSET, "가상자산", 10));
        assets.create(a, false, new AssetSnapshotCommand(root.id(), null, LocalDate.of(2025, 12, 31), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000));
        em.flush();

        var current = assetQueries.summary(a, YearMonth.of(2025, 12)).current();

        assertThat(current.totalAssets()).isEqualTo(1_000_000);
        assertThat(current.categoryBreakdown()).hasSize(5).last()
                .isEqualTo(new AssetSnapshotAggregates.CategoryAmount(root.id(), 1_000_000));
        assertThat(current.categoryBreakdown().stream().mapToLong(AssetSnapshotAggregates.CategoryAmount::amount).sum()).isEqualTo(1_000_000);
    }

    // ----- L3: 탈퇴 시 그룹 구조 데이터는 남은 그룹원(OWNER)에게 넘어간다 -----

    private FinanceAccount account(UUID user, boolean share, String name) {
        return accounts.create(user, share, new FinanceAccountCommand(FinanceAccount.Type.BANK, name, null, null, null, null));
    }

    private UUID ownerOf(String table, UUID id) {
        return jdbc.queryForObject("SELECT user_id FROM finance." + table + " WHERE id = ?", UUID.class, id);
    }

    @Test
    void L3_탈퇴자가_만든_그룹_카테고리_공유_계좌_그룹_예산은_승계_OWNER에게_넘어가_남은_그룹원_장부가_그대로다() {
        groupOf(b, a); // b가 OWNER, 탈퇴하면 a가 승계
        FinanceCategory kid = category(b, true, null, "육아");
        FinanceAccount family = account(b, true, "가족통장");
        var groupBudget = budgets.create(b, true, new FinanceBudgetCommand(kid.id(), LocalDate.of(2025, 1, 1), null, 500_000));
        FinanceCategory bPersonal = category(b, false, null, "B용돈");
        FinanceAccount bAccount = account(b, false, "B통장");
        transactions.create(a, true, new FinanceTransactionCommand(kid.id(), NOV, 50_000, "r"));
        transactions.create(b, true, new FinanceTransactionCommand(kid.id(), NOV, 7_000, "b가 입력"));
        assertThat(novExpense(a)).isEqualTo(57_000);
        FinanceGroupInvitation pendingByB = groups.invite(kid.groupId(), b, 24);

        erase.eraseUserData(b);
        em.flush();
        em.clear();

        assertThat(novExpense(a)).isEqualTo(50_000); // 탈퇴자가 입력한 그룹 거래만 빠진다(문서화된 결정)
        assertThat(accounts.list(a)).extracting(FinanceAccount::id).contains(family.id());
        assertThat(budgets.list(a, kid.id(), NOV)).extracting(budget -> budget.id()).containsExactly(groupBudget.id());
        assertThat(ownerOf("finance_categories", kid.id())).isEqualTo(a);
        assertThat(ownerOf("finance_accounts", family.id())).isEqualTo(a);
        assertThat(ownerOf("finance_budgets", groupBudget.id())).isEqualTo(a);
        assertThat(invitationStatus(pendingByB.code())).isEqualTo("EXPIRED"); // 탈퇴자가 발급한 대기 초대 만료
        assertThat(deleted(bPersonal.id())).isTrue(); // 개인 구조 데이터는 지금처럼 정리
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM finance.finance_accounts WHERE id = ?", Boolean.class, bAccount.id())).isTrue();
        // 넘겨받은 카테고리는 a가 계속 쓰고 고친다
        assertThatCode(() -> categories.update(kid.id(), a, new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "육아비", 10)))
                .doesNotThrowAnyException();

        assertThatCode(() -> erase.eraseUserData(b)).doesNotThrowAnyException(); // 다시 돌려도 같다
        em.flush();
        assertThat(ownerOf("finance_categories", kid.id())).isEqualTo(a);
    }

    @Test
    void L3_이미_떠난_그룹에_남긴_구조_데이터도_그_그룹_OWNER에게_넘어가고_혼자_쓰던_그룹_것은_지워진다() {
        UUID g = groupOf(a, b);
        FinanceCategory leftBehind = category(b, true, null, "공동식비");
        groups.leaveGroup(g, b, b);
        UUID solo = groups.invite(b, b, 24).groupId(); // b 혼자인 새 그룹(초대만 발급)
        FinanceCategory soloCategory = category(b, true, null, "혼자");

        erase.eraseUserData(b);
        em.flush();
        em.clear();

        assertThat(ownerOf("finance_categories", leftBehind.id())).isEqualTo(a);
        assertThat(deleted(leftBehind.id())).isFalse();
        assertThat(deleted(soloCategory.id())).isTrue(); // 남은 멤버가 없어 사라진 그룹 몫
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM finance.finance_groups WHERE id = ?", Boolean.class, solo)).isTrue();
    }

    // ----- 그룹 이탈 뒤 남은 계좌 연결은 계좌 삭제를 막지 않는다 -----

    @Test
    void 그룹을_떠난_뒤_볼_수_없는_기록의_계좌_연결은_계좌_삭제를_막지_않고_기록은_계좌를_그대로_가리킨다() {
        UUID g = groupOf(a, b);
        FinanceAccount bPersonal = account(b, false, "B통장");
        FinanceAccount groupAccount = account(a, true, "가족통장");
        var groupRecord = assets.create(b, true, new AssetSnapshotCommand(FinanceLedgerRulesTest.SYS_ASSET_DEPOSIT, bPersonal.id(),
                LocalDate.of(2025, 12, 31), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000));
        var bRecord = assets.create(b, false, new AssetSnapshotCommand(FinanceLedgerRulesTest.SYS_ASSET_DEPOSIT, groupAccount.id(),
                LocalDate.of(2025, 12, 31), AssetClass.CASH, Market.DOMESTIC, null, null, 2_000));
        em.flush();
        // 그룹에 있는 동안은 자기가 볼 수 있는 연결이라 막힌다
        assertThatThrownBy(() -> accounts.delete(bPersonal.id(), b)).isInstanceOf(FinanceAccount.LinkedAssetSnapshotsException.class);
        assertThatThrownBy(() -> accounts.delete(groupAccount.id(), b)).isInstanceOf(FinanceAccount.LinkedAssetSnapshotsException.class);

        groups.leaveGroup(g, b, b);
        em.flush();

        assertThatCode(() -> accounts.delete(bPersonal.id(), b)).doesNotThrowAnyException();     // 그룹 기록이 가리켜도
        assertThatCode(() -> accounts.delete(groupAccount.id(), a)).doesNotThrowAnyException();  // 떠난 b의 개인 기록이 가리켜도
        em.flush();
        em.clear();
        assertThat(jdbc.queryForObject("SELECT account_id FROM finance.finance_asset_snapshots WHERE id = ?", UUID.class, groupRecord.id()))
                .isEqualTo(bPersonal.id()); // 연결은 끊지 않는다
        assertThat(jdbc.queryForObject("SELECT account_id FROM finance.finance_asset_snapshots WHERE id = ?", UUID.class, bRecord.id()))
                .isEqualTo(groupAccount.id());
    }

    // ----- L11: 해체된 그룹·떠난 발급자의 초대는 쓸 수 없고, 해체된 그룹의 멤버십이 사용자를 잠그지 않는다 -----

    private String invitationStatus(String code) {
        em.flush();
        return jdbc.queryForObject("SELECT status FROM finance.finance_group_invitations WHERE code = ?", String.class, code);
    }

    @Test
    void L11_발급자가_떠나_그룹이_해체되면_대기_초대가_만료돼_수락이_409이고_받을_사람은_잠기지_않는다() {
        FinanceGroupInvitation invitation = groups.invite(a, a, 24);
        groups.leaveGroup(invitation.groupId(), a, a); // 마지막 멤버라 그룹 삭제

        assertThat(invitationStatus(invitation.code())).isEqualTo("EXPIRED");
        assertThatThrownBy(() -> groups.respondToInvitation(invitation.code(), b, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class);
        assertThatCode(() -> groups.invite(b, b, 24)).doesNotThrowAnyException();
    }

    @Test
    void L11_발급자가_그룹을_떠나면_그_사람의_대기_초대만_만료된다() {
        UUID g = groupOf(a, b); // a OWNER
        FinanceGroupInvitation byA = groups.invite(g, a, 24);
        groups.leaveGroup(g, a, a); // b가 OWNER 승계
        em.flush();
        em.clear(); // 역할 갱신은 벌크 UPDATE라 1차 캐시를 갱신하지 않는다 — 운영에서는 요청마다 새 트랜잭션
        FinanceGroupInvitation byB = groups.invite(g, b, 24);
        UUID c = user();

        assertThat(invitationStatus(byA.code())).isEqualTo("EXPIRED");
        assertThatThrownBy(() -> groups.respondToInvitation(byA.code(), c, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class);
        assertThatCode(() -> groups.respondToInvitation(byB.code(), c, FinanceGroupInvitation.Status.ACCEPTED)).doesNotThrowAnyException();
    }

    @Test
    void L11_예전에_남은_대기_초대도_그룹이_해체됐거나_발급자가_떠났으면_수락하지_못한다() {
        FinanceGroupInvitation dead = groups.invite(a, a, 24);
        groups.leaveGroup(dead.groupId(), a, a);
        // 만료 처리 이전에 남은 초대 — 상태를 PENDING으로 되돌려 재현한다
        jdbc.update("UPDATE finance.finance_group_invitations SET status = 'PENDING' WHERE code = ?", dead.code());

        assertThatThrownBy(() -> groups.respondToInvitation(dead.code(), b, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class)
                .hasMessageContaining("해체");
        assertThat(groups.listMyGroups(b)).isEmpty();
        assertThatCode(() -> groups.invite(b, b, 24)).doesNotThrowAnyException(); // 보이지 않는 멤버십이 생기지 않았다
    }

    @Test
    void L11_해체된_그룹에_남은_활성_멤버십이_있어도_새_그룹을_만들거나_초대를_수락할_수_있다() {
        UUID deadGroup = UUID.randomUUID();
        UUID c = user();
        // 운영 Q6 상태 재현 — 삭제된 그룹의 활성 멤버십
        jdbc.update("INSERT INTO finance.finance_groups (id, created_at, updated_at, deleted_at) VALUES (?, now(), now(), now())", deadGroup);
        jdbc.update("INSERT INTO finance.finance_group_members (id, group_id, user_id, role, joined_at) VALUES (?, ?, ?, 'MEMBER', now())",
                UUID.randomUUID(), deadGroup, b);
        jdbc.update("INSERT INTO finance.finance_group_members (id, group_id, user_id, role, joined_at) VALUES (?, ?, ?, 'MEMBER', now())",
                UUID.randomUUID(), deadGroup, c);
        assertThat(groups.listMyGroups(b)).isEmpty();

        FinanceGroupInvitation byA = groups.invite(a, a, 24);
        assertThatCode(() -> groups.respondToInvitation(byA.code(), b, FinanceGroupInvitation.Status.ACCEPTED)).doesNotThrowAnyException();
        assertThat(groups.listMyGroups(b)).extracting(group -> group.id()).containsExactly(byA.groupId());
        assertThatCode(() -> groups.invite(c, c, 24)).doesNotThrowAnyException();
    }

    // ----- L18: 같은 초대를 두 번 수락하지 못한다 -----

    @Test
    void L18_이미_수락된_초대는_다른_사람이_수락하지_못한다() {
        FinanceGroupInvitation invitation = groups.invite(a, a, 24);
        groups.respondToInvitation(invitation.code(), b, FinanceGroupInvitation.Status.ACCEPTED);
        UUID c = user();

        assertThatThrownBy(() -> groups.respondToInvitation(invitation.code(), c, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class);
        assertThat(groups.listMyGroups(c)).isEmpty();
    }

    // ----- L12: 예산 기간은 월 단위, 감싸는 겹침은 409, 겹침 조정은 같은 장부끼리 -----

    @Test
    void L12_무기한_예산이_새_예산을_감싸면_409이고_뒤쪽_예산이_사라지지_않는다() {
        FinanceCategory food = category(a, false, null, "식비B");
        budgets.create(a, false, new FinanceBudgetCommand(food.id(), LocalDate.of(2026, 1, 1), null, 500_000));

        assertThatThrownBy(() -> budgets.create(a, false, new FinanceBudgetCommand(food.id(), LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30), 700_000)))
                .isInstanceOf(FinanceBudget.OverlappingPeriodException.class);
        em.flush();
        assertThat(budgets.list(a, food.id(), LocalDate.of(2026, 7, 15))).extracting(FinanceBudget::amount).containsExactly(500_000L);
    }

    @Test
    void L12_월_중간_시작_예산은_400이라_그_달_배정액이_이중으로_잡히지_않는다() {
        FinanceCategory food = category(a, false, null, "식비C");
        budgets.create(a, false, new FinanceBudgetCommand(food.id(), LocalDate.of(2026, 1, 1), null, 500_000));

        assertThatThrownBy(() -> budgets.create(a, false, new FinanceBudgetCommand(food.id(), LocalDate.of(2026, 6, 15), null, 700_000)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> budgets.create(a, false, new FinanceBudgetCommand(food.id(), LocalDate.of(2026, 6, 1), null, 700_000)))
                .doesNotThrowAnyException(); // 월 1일이면 앞 예산을 5월 말로 잘라 넘겨받는다
    }

    @Test
    void L12_그룹_예산을_만들어도_겹치는_개인_예산은_그대로다() {
        groupOf(a, b);
        FinanceCategory food = category(a, true, null, "식비G");
        FinanceBudget personal = budgets.create(a, false, new FinanceBudgetCommand(food.id(), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), 300_000));

        budgets.create(a, true, new FinanceBudgetCommand(food.id(), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), 900_000));
        em.flush();
        em.clear();

        assertThat(jdbc.queryForObject("SELECT apply_end_date FROM finance.finance_budgets WHERE id = ?", LocalDate.class, personal.id()))
                .isEqualTo(LocalDate.of(2026, 12, 31));
    }
}
