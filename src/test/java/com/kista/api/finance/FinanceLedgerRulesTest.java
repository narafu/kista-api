package com.kista.api.finance;

import com.kista.api.finance.application.service.AssetSnapshotService;
import com.kista.api.finance.application.service.FinanceFlowQueryService;
import com.kista.api.finance.application.service.BulkFinanceRegisterService;
import com.kista.api.finance.application.service.FinanceAccountService;
import com.kista.api.finance.application.service.FinanceBudgetService;
import com.kista.api.finance.application.service.FinanceCategoryService;
import com.kista.api.finance.application.service.FinanceGroupService;
import com.kista.api.finance.application.service.FinanceTransactionService;
import com.kista.api.finance.application.service.MonthlyClosingService;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAccountCommand;
import com.kista.api.finance.domain.model.FinanceBudgetCommand;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryCommand;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.FlowPeriod;
import com.kista.api.finance.domain.model.Market;
import com.kista.api.finance.domain.model.MonthlyClosing;
import com.kista.tradingcore.calendar.application.service.MarketCalendarRefreshService;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.NoSuchElementException;

// 장부 범위 규칙을 실제 서비스·실 DB로 잠근다(트랜잭션 롤백, 행을 남기지 않는다) — 2026-12-21 가계부 검토.
// 그룹 가입·이탈·마감처럼 여러 서비스와 쿼리가 함께 맞물리는 경로라 단위 테스트의 mock으로는 고정되지 않는다.
// @MockitoBean 구성은 ApplicationContextLoadTest와 같게 둬 컨텍스트 캐시를 함께 쓴다. TradingErrorReportPort를 mock하므로
// application.service 패키지에 두지 않는다(HexagonalArchitectureTest 가드가 테스트 클래스도 본다).
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
@DisplayName("가계부 장부 범위 규칙 (실 DB)")
class FinanceLedgerRulesTest {

    static final UUID SYS_ASSET_DEPOSIT = UUID.fromString("f1000000-0000-4000-8000-000000000401"); // 시스템 자산 L1 "예적금"
    static final UUID SYS_EXPENSE_LIVING = UUID.fromString("f1000000-0000-4000-8000-000000000202"); // 시스템 소비 "생활비"
    static final LocalDate NOV = LocalDate.of(2025, 11, 10);
    static final FlowPeriod NOV_PERIOD = new FlowPeriod(YearMonth.of(2025, 11), FlowPeriod.Mode.MONTHLY);

    @MockitoBean MarketCalendarRefreshService marketCalendarRefreshService; // 기동 잡의 외부 호출 차단
    @MockitoBean TradingErrorReportPort tradingErrorReportPort;

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired FinanceTransactionService transactions;
    @Autowired FinanceFlowQueryService flows;
    @Autowired FinanceGroupService groups;
    @Autowired MonthlyClosingService closings;
    @Autowired FinanceCategoryService categories;
    @Autowired FinanceBudgetService budgets;
    @Autowired AssetSnapshotService assets;
    @Autowired FinanceAccountService accounts;
    @Autowired BulkFinanceRegisterService bulk;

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

    private FinanceTransaction expense(UUID user, boolean share, UUID categoryId, long amount) {
        return transactions.create(user, share, new FinanceTransactionCommand(categoryId, NOV, amount, "메모"));
    }

    private long novExpense(UUID user) {
        em.flush();
        return flows.summary(user, FinanceCategory.Type.EXPENSE, NOV_PERIOD).total();
    }

    private FinanceCategory category(UUID user, boolean share, String name) {
        return categories.create(user, share, new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, name, 10));
    }

    private FinanceAccount account(UUID user, boolean share) {
        return accounts.create(user, share, new FinanceAccountCommand(FinanceAccount.Type.BANK, "통장", null, null, null, null));
    }

    private AssetSnapshotCommand assetCommand(UUID categoryId, UUID accountId, String memo) {
        return new AssetSnapshotCommand(categoryId, accountId, LocalDate.of(2025, 12, 31), AssetClass.CASH, Market.DOMESTIC, null, memo, 1_000);
    }

    // ----- 쓰기 권한은 기록이 속한 장부 = 요청자의 현재 장부 -----

    @Test
    void 그룹을_떠난_입력자는_그룹에_남은_자기_기록을_수정_삭제_공유해제_전환_복구하지_못하고_마감된_합계가_지켜진다() {
        UUID g = groupOf(a, b);
        FinanceTransaction t = expense(b, true, SYS_EXPENSE_LIVING, 100_000);
        FinanceTransaction deleted = expense(b, true, SYS_EXPENSE_LIVING, 5_000);
        transactions.delete(deleted.id(), b);
        closings.setCompleted(a, "2025-11", true);
        groups.leaveGroup(g, b, b);
        FinanceTransactionCommand edit = new FinanceTransactionCommand(SYS_EXPENSE_LIVING, NOV, 1, "고침");

        assertThatThrownBy(() -> transactions.delete(t.id(), b)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> transactions.update(t.id(), b, edit)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> transactions.unshare(t.id(), b)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> transactions.restore(deleted.id(), b)).isInstanceOf(SecurityException.class);
        assertThat(novExpense(a)).isEqualTo(100_000); // 마감된 그룹 11월 합계 그대로
    }

    @Test
    void 그룹을_떠나_새_그룹에_들어가도_예전_그룹의_기록을_새_그룹으로_옮기지_못한다() {
        UUID g = groupOf(a, b);
        FinanceTransaction t = expense(b, true, SYS_EXPENSE_LIVING, 100_000);
        groups.leaveGroup(g, b, b);
        UUID c = user();
        groupOf(b, c); // b가 새 그룹을 만든다

        assertThatThrownBy(() -> transactions.shareToGroup(t.id(), b)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> transactions.unshare(t.id(), b)).isInstanceOf(SecurityException.class);
        assertThat(novExpense(a)).isEqualTo(100_000);
    }

    @Test
    void 지금_그룹원은_남이_올린_그룹_기록도_공유_해제할_수_있다() {
        groupOf(a, b);
        FinanceTransaction t = expense(b, true, SYS_EXPENSE_LIVING, 100_000);

        assertThatCode(() -> transactions.unshare(t.id(), a)).doesNotThrowAnyException(); // 문서화된 정책 유지
    }

    @Test
    void 그룹을_떠나면_예전_그룹_카테고리를_새_기록에_쓰지_못한다() {
        UUID g = groupOf(a, b);
        FinanceCategory groupCategory = category(b, true, "공동식비");
        groups.leaveGroup(g, b, b);

        assertThatThrownBy(() -> expense(b, false, groupCategory.id(), 1_000)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> categories.update(groupCategory.id(), b,
                new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "바꿈", 1))).isInstanceOf(SecurityException.class);
    }

    @Test
    void 그룹_밖_사람은_개인_기록을_못_쓰고_본인은_쓴다() {
        FinanceTransaction mine = expense(a, false, SYS_EXPENSE_LIVING, 1_000);

        assertThatThrownBy(() -> transactions.delete(mine.id(), b)).isInstanceOf(SecurityException.class);
        assertThatCode(() -> transactions.delete(mine.id(), a)).doesNotThrowAnyException();
    }

    // ----- 마감 판정은 기록의 장부 기준 -----

    @Test
    void 개인_마감_뒤_그룹에_들어가도_개인_기록의_마감이_풀리지_않고_목록에도_마감으로_보인다() {
        FinanceTransaction mine = expense(a, false, SYS_EXPENSE_LIVING, 10_000);
        closings.setCompleted(a, "2025-11", true);
        groupOf(b, a); // 그룹의 11월은 미마감

        assertThatThrownBy(() -> transactions.delete(mine.id(), a)).isInstanceOf(MonthlyClosing.MonthClosedException.class);
        assertThatThrownBy(() -> expense(a, false, SYS_EXPENSE_LIVING, 1)).isInstanceOf(MonthlyClosing.MonthClosedException.class);
        assertThatCode(() -> expense(a, true, SYS_EXPENSE_LIVING, 1)).doesNotThrowAnyException(); // 그룹 장부는 열려 있다
        assertThat(closings.list(a)).filteredOn(c -> c.month().equals("2025-11"))
                .singleElement().extracting(MonthlyClosing::completed).isEqualTo(true);
    }

    @Test
    void 그룹_마감은_그룹원의_개인_기록도_막는다() {
        groupOf(a, b);
        FinanceTransaction bPersonal = expense(b, false, SYS_EXPENSE_LIVING, 10_000);
        closings.setCompleted(a, "2025-11", true);

        assertThatThrownBy(() -> transactions.delete(bPersonal.id(), b)).isInstanceOf(MonthlyClosing.MonthClosedException.class);
        assertThatThrownBy(() -> expense(b, false, SYS_EXPENSE_LIVING, 1)).isInstanceOf(MonthlyClosing.MonthClosedException.class);
    }

    @Test
    void 그룹원이_마감을_풀면_그룹에_들어오기_전_해_둔_개인_마감도_풀린다() {
        FinanceTransaction mine = expense(a, false, SYS_EXPENSE_LIVING, 10_000);
        closings.setCompleted(a, "2025-11", true);
        groupOf(b, a);

        closings.setCompleted(a, "2025-11", false);
        em.flush();
        em.clear(); // 네이티브 upsert는 1차 캐시의 마감 엔티티를 갱신하지 않는다 — 운영에서는 요청마다 새 트랜잭션

        assertThat(closings.list(a)).filteredOn(c -> c.month().equals("2025-11"))
                .singleElement().extracting(MonthlyClosing::completed).isEqualTo(false);
        assertThatCode(() -> transactions.delete(mine.id(), a)).doesNotThrowAnyException();
    }

    @Test
    void 그룹_기록을_남의_개인_장부로_보내는_해제는_소유자의_개인_마감도_본다() {
        UUID g = groupOf(a, b);
        FinanceTransaction t = expense(b, true, SYS_EXPENSE_LIVING, 10_000);
        groups.leaveGroup(g, b, b);
        closings.setCompleted(b, "2025-11", true); // 그룹을 떠난 b의 개인 11월 마감

        assertThatThrownBy(() -> transactions.unshare(t.id(), a)).isInstanceOf(MonthlyClosing.MonthClosedException.class);
    }

    // ----- 그룹 기록의 카테고리는 시스템이거나 그 그룹 것 -----

    @Test
    void 그룹_거래에_개인_카테고리를_붙이지_못해_그룹원_합계가_같다() {
        groupOf(a, b);
        FinanceCategory mine = category(a, false, "A용돈");
        FinanceCategory shared = category(a, true, "공동생활");

        assertThatThrownBy(() -> expense(a, true, mine.id(), 100_000)).isInstanceOf(IllegalArgumentException.class);
        FinanceTransaction ok = expense(a, true, shared.id(), 100_000);
        assertThat(novExpense(a)).isEqualTo(novExpense(b)).isEqualTo(100_000);

        FinanceCategory bMine = category(b, false, "B용돈");
        assertThatThrownBy(() -> transactions.update(ok.id(), b, new FinanceTransactionCommand(bMine.id(), NOV, 1, "x")))
                .isInstanceOf(IllegalArgumentException.class);
        FinanceTransaction personal = expense(a, false, mine.id(), 1_000);
        assertThatThrownBy(() -> transactions.shareToGroup(personal.id(), a)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 그룹_예산과_그룹_자산에도_개인_카테고리를_붙이지_못한다() {
        groupOf(a, b);
        FinanceCategory mine = category(a, false, "A용돈");
        FinanceCategory myAsset = categories.create(a, false, new FinanceCategoryCommand(SYS_ASSET_DEPOSIT, FinanceCategory.Type.ASSET, "A비상금", 10));
        FinanceBudgetCommand budget = new FinanceBudgetCommand(mine.id(), LocalDate.of(2026, 1, 1), null, 500_000);

        assertThatThrownBy(() -> budgets.create(a, true, budget)).isInstanceOf(IllegalArgumentException.class);
        var personalBudget = budgets.create(a, false, budget);
        assertThatThrownBy(() -> budgets.shareToGroup(personalBudget.id(), a)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> assets.create(a, true, assetCommand(myAsset.id(), null, "m"))).isInstanceOf(IllegalArgumentException.class);
        AssetSnapshot personalAsset = assets.create(a, false, assetCommand(myAsset.id(), null, "m"));
        assertThatThrownBy(() -> assets.shareToGroup(personalAsset.id(), a)).isInstanceOf(IllegalArgumentException.class);
    }

    // ----- 자산 기록의 계좌는 활성이고 내 장부 것 -----

    @Test
    void 남의_계좌_없는_계좌_삭제된_계좌는_연결하지_못한다() {
        UUID c = user();
        FinanceAccount aAccount = account(a, false);
        FinanceAccount cDeleted = account(c, false);
        accounts.delete(cDeleted.id(), c);

        assertThatThrownBy(() -> assets.create(c, false, assetCommand(SYS_ASSET_DEPOSIT, aAccount.id(), "m"))).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> assets.create(c, false, assetCommand(SYS_ASSET_DEPOSIT, UUID.randomUUID(), "m"))).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> assets.create(c, false, assetCommand(SYS_ASSET_DEPOSIT, cDeleted.id(), "m"))).isInstanceOf(NoSuchElementException.class);
        AssetSnapshot own = assets.create(c, false, assetCommand(SYS_ASSET_DEPOSIT, null, "m"));
        assertThatThrownBy(() -> assets.update(own.id(), c, assetCommand(SYS_ASSET_DEPOSIT, aAccount.id(), "m"))).isInstanceOf(SecurityException.class);
        em.flush();
        assertThatCode(() -> accounts.delete(aAccount.id(), a)).doesNotThrowAnyException(); // 주인이 계좌를 지울 수 있다
    }

    @Test
    void 그룹_기록은_그_그룹_계좌나_본인_계좌를_연결하고_그룹원은_연결된_계좌를_그대로_둔_채_고칠_수_있다() {
        groupOf(a, b);
        FinanceAccount aPersonal = account(a, false);
        FinanceAccount groupAccount = account(b, true);
        FinanceAccount bPersonal = account(b, false);

        AssetSnapshot shared = assets.create(a, true, assetCommand(SYS_ASSET_DEPOSIT, aPersonal.id(), "m"));
        assertThatCode(() -> assets.create(a, false, assetCommand(SYS_ASSET_DEPOSIT, groupAccount.id(), "m"))).doesNotThrowAnyException();
        assertThatCode(() -> assets.update(shared.id(), b, assetCommand(SYS_ASSET_DEPOSIT, aPersonal.id(), "고침"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> assets.create(a, true, assetCommand(SYS_ASSET_DEPOSIT, bPersonal.id(), "m"))).isInstanceOf(SecurityException.class);
    }

    // ----- 삭제된 카테고리를 새로 참조하지 않는다 -----

    @Test
    void 삭제된_카테고리로_거래_예산_자산을_새로_등록하거나_그_아래_카테고리를_만들지_못한다() {
        FinanceCategory dining = category(a, false, "외식");
        FinanceCategory myAsset = categories.create(a, false, new FinanceCategoryCommand(SYS_ASSET_DEPOSIT, FinanceCategory.Type.ASSET, "A비상금", 10));
        FinanceTransaction other = expense(a, false, SYS_EXPENSE_LIVING, 1_000);
        categories.delete(dining.id(), a);
        categories.delete(myAsset.id(), a);
        em.flush();

        assertThatThrownBy(() -> expense(a, false, dining.id(), 30_000)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> transactions.update(other.id(), a, new FinanceTransactionCommand(dining.id(), NOV, 1, "x")))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> budgets.create(a, false, new FinanceBudgetCommand(dining.id(), LocalDate.of(2026, 1, 1), null, 1)))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> assets.create(a, false, assetCommand(myAsset.id(), null, "m"))).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> categories.create(a, false, new FinanceCategoryCommand(dining.id(), FinanceCategory.Type.EXPENSE, "하위", 1)))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void 카테고리가_지워진_기록도_카테고리를_그대로_둔_채_고칠_수_있다() {
        FinanceCategory dining = category(a, false, "외식");
        FinanceTransaction t = expense(a, false, dining.id(), 30_000);
        categories.delete(dining.id(), a);
        em.flush();

        assertThatCode(() -> transactions.update(t.id(), a, new FinanceTransactionCommand(dining.id(), NOV, 31_000, "고침")))
                .doesNotThrowAnyException();
    }

    @Test
    void 카테고리_공유가_해제돼도_그룹원은_그_카테고리를_둔_채_그룹_거래_예산_자산을_고칠_수_있다() {
        groupOf(a, b);
        FinanceCategory shared = category(a, true, "공동식비");
        FinanceCategory sharedAsset = categories.create(a, true, new FinanceCategoryCommand(null, FinanceCategory.Type.ASSET, "공동자산", 10));
        FinanceTransaction t = expense(b, true, shared.id(), 10_000);
        LocalDate jan = LocalDate.of(2026, 1, 1);
        var budget = budgets.create(b, true, new FinanceBudgetCommand(shared.id(), jan, null, 100_000));
        AssetSnapshot asset = assets.create(b, true, assetCommand(sharedAsset.id(), null, "m"));
        em.flush();
        categories.unshare(shared.id(), a);
        categories.unshare(sharedAsset.id(), a);
        em.flush();
        em.clear();

        // 그대로 두면 새 참조가 아니다 — 입력자(b)도, 카테고리 주인(a)도 고친다
        for (UUID member : List.of(b, a)) {
            assertThatCode(() -> transactions.update(t.id(), member, new FinanceTransactionCommand(shared.id(), NOV, 11_000, "고침"))).doesNotThrowAnyException();
            assertThatCode(() -> budgets.update(budget.id(), member, new FinanceBudgetCommand(shared.id(), jan, null, 110_000))).doesNotThrowAnyException();
            assertThatCode(() -> assets.update(asset.id(), member, assetCommand(sharedAsset.id(), null, "고침"))).doesNotThrowAnyException();
        }
        // 장부 밖 카테고리로 바꾸는 것은 막는다
        FinanceTransaction other = expense(b, true, SYS_EXPENSE_LIVING, 1_000);
        FinanceTransactionCommand move = new FinanceTransactionCommand(shared.id(), NOV, 1_000, "옮김");
        assertThatThrownBy(() -> transactions.update(other.id(), b, move)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> transactions.update(other.id(), a, move)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 그룹을_떠나도_그룹_카테고리를_쓴_내_개인_거래를_고칠_수_있다() {
        UUID g = groupOf(a, b);
        FinanceCategory shared = category(a, true, "공동식비");
        FinanceTransaction mine = expense(b, false, shared.id(), 10_000);
        groups.leaveGroup(g, b, b);

        assertThatCode(() -> transactions.update(mine.id(), b, new FinanceTransactionCommand(shared.id(), NOV, 11_000, "고침")))
                .doesNotThrowAnyException();
    }

    @Test
    void 예외_일괄_등록은_지난달_자산을_삭제된_카테고리_그대로_이어_등록한다() {
        FinanceCategory myAsset = categories.create(a, false, new FinanceCategoryCommand(SYS_ASSET_DEPOSIT, FinanceCategory.Type.ASSET, "A비상금", 10));
        categories.delete(myAsset.id(), a);
        em.flush();

        var result = bulk.register(a, false, List.of(assetCommand(myAsset.id(), null, "이월")), List.of());

        assertThat(result.assetSuccessCount()).isEqualTo(1);
        assertThat(result.failures()).isEmpty();
    }

    // ----- 계좌번호 중복은 장부(개인 장부·그룹 장부) 범위 -----

    private FinanceAccount numbered(UUID user, boolean share, String accountNo) {
        return accounts.create(user, share, new FinanceAccountCommand(FinanceAccount.Type.BANK, "통장", accountNo, null, null, null));
    }

    @Test
    void 계좌번호_중복은_같은_장부에서만_409이고_문구에_번호가_없다() {
        UUID c = user();
        FinanceAccount aPersonal = numbered(a, false, "1234567890");
        // 다른 사용자(C)의 개인 장부 — 예전엔 409 "이미 등록된 계좌번호입니다: 1234567890"으로 번호 존재가 드러났다
        assertThatCode(() -> numbered(c, false, "1234567890")).doesNotThrowAnyException();
        assertThatThrownBy(() -> numbered(a, false, "1234567890"))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class)
                .hasMessageNotContaining("1234567890");

        // 그룹 장부는 개인 장부와 따로 — B가 그룹에 같은 번호를 올릴 수 있고, A가 개인 계좌를 그 그룹으로 옮기면 409
        groupOf(a, b);
        FinanceAccount bShared = numbered(b, true, "1234567890");
        assertThatThrownBy(() -> accounts.shareToGroup(aPersonal.id(), a)).isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
        // 그룹 계좌를 소유자(B) 개인 장부로 되돌릴 때 B 개인 장부에 같은 번호가 있으면 409
        numbered(b, false, "1234567890");
        assertThatThrownBy(() -> accounts.unshare(bShared.id(), a)).isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
        // A 개인 계좌를 지운 뒤 같은 장부에 새로 등록했으면 복구는 409
        accounts.delete(aPersonal.id(), a);
        numbered(a, false, "1234567890");
        em.flush();
        assertThatThrownBy(() -> accounts.restore(aPersonal.id(), a)).isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
    }

    @Test
    void 삭제된_카테고리의_무기한_예산은_거래가_있던_달에만_배정액에_잡힌다() {
        FinanceCategory dining = category(a, false, "외식");
        expense(a, false, dining.id(), 30_000);
        budgets.create(a, false, new FinanceBudgetCommand(dining.id(), LocalDate.of(2025, 11, 1), null, 100_000));
        categories.delete(dining.id(), a);
        em.flush();
        em.clear();

        assertThat(flows.budgetProgress(a, FinanceCategory.Type.EXPENSE, NOV_PERIOD).nodes()).singleElement()
                .satisfies(n -> assertThat(n.allocated()).isEqualTo(100_000));
        FlowPeriod december = new FlowPeriod(YearMonth.of(2025, 12), FlowPeriod.Mode.MONTHLY);
        assertThat(flows.budgetProgress(a, FinanceCategory.Type.EXPENSE, december).nodes()).isEmpty();
    }

    @Test
    void 카테고리_공유_전환과_해제는_바뀐_장부를_응답한다() {
        UUID g = groupOf(a, b);
        FinanceCategory mine = category(a, false, "외식");

        assertThat(categories.shareToGroup(mine.id(), a).groupId()).isEqualTo(g);
        em.clear();
        assertThat(categories.unshare(mine.id(), a).groupId()).isNull();
    }

    @Test
    void 마감된_달은_그룹_기록_삭제가_막힌다() {
        groupOf(a, b);
        FinanceTransaction t = expense(b, true, SYS_EXPENSE_LIVING, 100_000);
        closings.setCompleted(a, "2025-11", true);

        assertThatThrownBy(() -> transactions.delete(t.id(), b)).isInstanceOf(MonthlyClosing.MonthClosedException.class);
    }
}
