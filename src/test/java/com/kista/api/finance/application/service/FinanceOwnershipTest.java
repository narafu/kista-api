package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
import com.kista.api.finance.adapter.out.persistence.FinanceBudgetStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.adapter.out.user.FinanceMemberAdapter;
import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAccountCommand;
import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceBudgetCommand;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryCommand;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.Market;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

// 가계부 서비스 5개가 소유권 검사를 부르는지 서비스·메서드를 행으로 확인한다. 규칙 자체는 FinanceScopeTest·GroupShareSupportTest,
// 403 매핑은 ExceptionResponseTableTest가 본다. 시스템 카테고리 거부는 다른 규칙이라 FinanceCategoryServiceTest에 둔다
@DisplayName("가계부 서비스 소유권 검사")
class FinanceOwnershipTest {

    private static final UUID ID = UUID.randomUUID();          // 대상 기록
    private static final UUID CATEGORY = UUID.randomUUID();    // 기록·커맨드의 카테고리
    private static final UUID ME = UUID.randomUUID();          // 요청자
    private static final UUID OTHER = UUID.randomUUID();       // 다른 사용자
    private static final UUID MY_GROUP = UUID.randomUUID();    // 요청자의 현재 그룹
    private static final UUID OTHER_GROUP = UUID.randomUUID(); // 요청자가 속하지 않은(떠난) 그룹
    private static final LocalDate DATE = LocalDate.of(2026, 1, 1);

    // 요청자의 현재 장부 밖에 있는 기록 — 기록의 그룹·입력자와 요청자의 현재 그룹
    private enum Outside {
        OTHERS_PERSONAL(null, OTHER, null),
        OTHERS_GROUP_WITHOUT_MY_GROUP(OTHER_GROUP, OTHER, null),
        OTHERS_GROUP(OTHER_GROUP, OTHER, MY_GROUP),
        MINE_LEFT_IN_FORMER_GROUP(OTHER_GROUP, ME, MY_GROUP);

        private final UUID recordGroupId;
        private final UUID recordUserId;
        private final UUID myGroupId;

        Outside(UUID recordGroupId, UUID recordUserId, UUID myGroupId) {
            this.recordGroupId = recordGroupId;
            this.recordUserId = recordUserId;
            this.myGroupId = myGroupId;
        }
    }

    // 표의 한 행 — 서비스·메서드와 그 호출
    private record Write(String name, boolean share, Consumer<Services> call) {}

    private static final List<Write> WRITES = List.of(
            write("account.update", s -> s.account.update(ID, ME, accountCommand())),
            write("account.delete", s -> s.account.delete(ID, ME)),
            write("account.restore", s -> s.account.restore(ID, ME)),
            share("account.shareToGroup", s -> s.account.shareToGroup(ID, ME)),
            write("account.unshare", s -> s.account.unshare(ID, ME)),
            write("transaction.update", s -> s.transaction.update(ID, ME, transactionCommand())),
            write("transaction.delete", s -> s.transaction.delete(ID, ME)),
            write("transaction.restore", s -> s.transaction.restore(ID, ME)),
            share("transaction.shareToGroup", s -> s.transaction.shareToGroup(ID, ME)),
            write("transaction.unshare", s -> s.transaction.unshare(ID, ME)),
            write("assetSnapshot.update", s -> s.assetSnapshot.update(ID, ME, assetCommand())),
            write("assetSnapshot.delete", s -> s.assetSnapshot.delete(ID, ME)),
            write("assetSnapshot.restore", s -> s.assetSnapshot.restore(ID, ME)),
            share("assetSnapshot.shareToGroup", s -> s.assetSnapshot.shareToGroup(ID, ME)),
            write("assetSnapshot.unshare", s -> s.assetSnapshot.unshare(ID, ME)),
            write("budget.update", s -> s.budget.update(ID, ME, budgetCommand())),
            write("budget.delete", s -> s.budget.delete(ID, ME)),
            share("budget.shareToGroup", s -> s.budget.shareToGroup(ID, ME)),
            write("budget.unshare", s -> s.budget.unshare(ID, ME)),
            write("category.update", s -> s.category.update(ID, ME, new FinanceCategoryCommand(null, null, "식비", 0))),
            write("category.delete", s -> s.category.delete(ID, ME)),
            write("category.restore", s -> s.category.restore(ID, ME)),
            share("category.shareToGroup", s -> s.category.shareToGroup(ID, ME)),
            write("category.unshare", s -> s.category.unshare(ID, ME)));

    static Stream<Arguments> writesOutsideMyLedger() {
        return WRITES.stream().flatMap(w -> Arrays.stream(Outside.values()).map(o -> Arguments.of(w.name(), o, w)));
    }

    @ParameterizedTest(name = "{0} — {1}")
    @MethodSource("writesOutsideMyLedger")
    @DisplayName("내 장부 밖 기록의 수정·삭제·복구·공유 전환·해제는 403이고 아무것도 쓰지 않는다")
    void write_outsideMyLedger_isDeniedWithoutWriting(String name, Outside outside, Write write) {
        Services services = new Services(outside, null); // 카테고리는 시스템 — 카테고리 검사가 403을 대신 내 기록 검사 누락을 가리지 않게
        // 남의 기록 공유 전환만 소유자 검사가 먼저 걸려 문구가 다르다
        String message = write.share() && outside.recordUserId != ME ? "본인 소유" : "접근 권한이 없습니다";

        assertThatThrownBy(() -> write.call().accept(services))
                .isExactlyInstanceOf(SecurityException.class)
                .hasMessageContaining(message);
        services.verifyNothingWritten();
    }

    static Stream<Arguments> createsWithCategory() {
        return Stream.of(
                Arguments.of("transaction.create", (Consumer<Services>) s -> s.transaction.create(ME, false, transactionCommand())),
                Arguments.of("assetSnapshot.create", (Consumer<Services>) s -> s.assetSnapshot.create(ME, false, assetCommand())),
                Arguments.of("budget.create", (Consumer<Services>) s -> s.budget.create(ME, false, budgetCommand())));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("createsWithCategory")
    @DisplayName("남의 개인 카테고리로 등록하면 403이고 아무것도 쓰지 않는다")
    void create_withOthersCategory_isDeniedWithoutWriting(String name, Consumer<Services> create) {
        Services services = new Services(Outside.OTHERS_PERSONAL, OTHER);

        assertThatThrownBy(() -> create.accept(services))
                .isExactlyInstanceOf(SecurityException.class)
                .hasMessageContaining("카테고리에 대한 접근 권한이 없습니다");
        services.verifyNothingWritten();
    }

    private static Write write(String name, Consumer<Services> call) {
        return new Write(name, false, call);
    }

    private static Write share(String name, Consumer<Services> call) {
        return new Write(name, true, call);
    }

    private static FinanceAccountCommand accountCommand() {
        return new FinanceAccountCommand(FinanceAccount.Type.SECURITIES, "계좌", "1234", null, null, null);
    }

    private static FinanceTransactionCommand transactionCommand() {
        return new FinanceTransactionCommand(CATEGORY, DATE, 1_000L, null);
    }

    private static AssetSnapshotCommand assetCommand() {
        return new AssetSnapshotCommand(CATEGORY, null, DATE, AssetClass.CASH, Market.DOMESTIC, null, null, 1_000L);
    }

    private static FinanceBudgetCommand budgetCommand() {
        return new FinanceBudgetCommand(CATEGORY, DATE, null, 1_000L);
    }

    // 다섯 서비스와 mock 저장소 — 어느 조회로 읽어도 같은 장부 밖 기록이 나온다
    private static final class Services {

        private final FinanceAccountStore accountStore = mock(FinanceAccountStore.class);
        private final FinanceTransactionStore transactionStore = mock(FinanceTransactionStore.class);
        private final AssetSnapshotStore assetSnapshotStore = mock(AssetSnapshotStore.class);
        private final FinanceBudgetStore budgetStore = mock(FinanceBudgetStore.class);
        private final FinanceCategoryStore categoryStore = mock(FinanceCategoryStore.class);
        private final FinanceGroupStore groupStore = mock(FinanceGroupStore.class);
        private final FinanceMemberAdapter memberAdapter = mock(FinanceMemberAdapter.class);
        private final MonthlyClosingGuard closingGuard = mock(MonthlyClosingGuard.class);

        private final FinanceAccountService account =
                new FinanceAccountService(accountStore, groupStore, assetSnapshotStore, memberAdapter);
        private final FinanceTransactionService transaction =
                new FinanceTransactionService(transactionStore, groupStore, categoryStore, closingGuard, memberAdapter);
        private final AssetSnapshotService assetSnapshot =
                new AssetSnapshotService(assetSnapshotStore, groupStore, categoryStore, accountStore, closingGuard, memberAdapter);
        private final FinanceBudgetService budget = new FinanceBudgetService(budgetStore, groupStore, categoryStore);
        private final FinanceCategoryService category = new FinanceCategoryService(categoryStore, groupStore, memberAdapter, mock(ApplicationEventPublisher.class));

        private Services(Outside o, UUID categoryUserId) {
            when(groupStore.findCurrentGroupId(ME)).thenReturn(Optional.ofNullable(o.myGroupId));
            when(memberAdapter.exists(o.recordUserId)).thenReturn(true);

            FinanceAccount a = new FinanceAccount(ID, o.recordGroupId, o.recordUserId, FinanceAccount.Type.SECURITIES,
                    "계좌", "1234", null, null, null, null);
            when(accountStore.findByIdOrThrow(ID)).thenReturn(a);
            when(accountStore.findActiveByIdOrThrow(ID)).thenReturn(a);

            FinanceTransaction t = new FinanceTransaction(ID, o.recordGroupId, CATEGORY, o.recordUserId, DATE, 1_000L, null, null);
            when(transactionStore.findByIdOrThrow(ID)).thenReturn(t);
            when(transactionStore.findIncludingDeleted(ID)).thenReturn(Optional.of(t));

            AssetSnapshot s = new AssetSnapshot(ID, o.recordGroupId, CATEGORY, null, o.recordUserId, DATE,
                    AssetClass.CASH, Market.DOMESTIC, null, null, 1_000L, null);
            when(assetSnapshotStore.findByIdOrThrow(ID)).thenReturn(s);
            when(assetSnapshotStore.findIncludingDeleted(ID)).thenReturn(Optional.of(s));

            when(budgetStore.findByIdOrThrow(ID)).thenReturn(
                    new FinanceBudget(ID, o.recordGroupId, CATEGORY, o.recordUserId, DATE, null, 1_000L, null));

            stubCategory(ID, o.recordGroupId, o.recordUserId);     // 카테고리 서비스의 대상 기록
            stubCategory(CATEGORY, null, categoryUserId);          // 기록·커맨드가 참조하는 카테고리(null이면 시스템)
        }

        private void stubCategory(UUID id, UUID groupId, UUID userId) {
            FinanceCategory c = new FinanceCategory(id, groupId, null, userId, FinanceCategory.Type.EXPENSE, "식비", 0, null);
            when(categoryStore.findByIdOrThrow(id)).thenReturn(c);
            when(categoryStore.findActiveByIdOrThrow(id)).thenReturn(c);
        }

        // 저장소에는 조회(find*·exists*)만 불렸어야 한다 — 쓰기 메서드 이름을 나열하지 않아 새 쓰기가 생겨도 잡힌다
        private void verifyNothingWritten() {
            assertThat(Stream.of(accountStore, transactionStore, assetSnapshotStore, budgetStore, categoryStore, groupStore)
                    .flatMap(store -> mockingDetails(store).getInvocations().stream())
                    .map(invocation -> invocation.getMethod().getName()))
                    .allMatch(method -> method.startsWith("find") || method.startsWith("exists"));
        }
    }
}
