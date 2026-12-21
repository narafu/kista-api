package com.kista.api.finance.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 13 U6: 서비스 update가 필드를 다시 나열하던 생성자 호출을 with(command)로 바꿨다.
// 식별자·소유(id·groupId·userId)·createdAt은 기존 값, 나머지는 커맨드 값이라는 매핑을 필드 전부로 고정한다.
@DisplayName("가계부 record with(command) — 수정 사본의 필드 매핑")
class FinanceRecordWithTest {

    private static final UUID ID = UUID.randomUUID();
    private static final UUID GROUP_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID OLD_CATEGORY = UUID.randomUUID();
    private static final UUID NEW_CATEGORY = UUID.randomUUID();
    private static final Instant CREATED_AT = Instant.parse("2026-01-02T03:04:05Z");

    @Test
    void 계좌는_입력_필드만_커맨드로_바꾼다() {
        var existing = new FinanceAccount(ID, GROUP_ID, USER_ID, FinanceAccount.Type.BANK, "old", "111",
                "m", "i", "o", CREATED_AT);
        var command = new FinanceAccountCommand(FinanceAccount.Type.SECURITIES, "new", null, "m2", "i2", "o2");

        assertThat(existing.with(command)).isEqualTo(new FinanceAccount(ID, GROUP_ID, USER_ID,
                FinanceAccount.Type.SECURITIES, "new", null, "m2", "i2", "o2", CREATED_AT));
    }

    @Test
    void 예산은_입력_필드만_커맨드로_바꾸고_종료일만_바꾼_사본도_만든다() {
        var existing = new FinanceBudget(ID, GROUP_ID, OLD_CATEGORY, USER_ID,
                LocalDate.of(2026, 1, 1), null, 100L, CREATED_AT);
        var command = new FinanceBudgetCommand(NEW_CATEGORY, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 31), 200L);

        assertThat(existing.with(command)).isEqualTo(new FinanceBudget(ID, GROUP_ID, NEW_CATEGORY, USER_ID,
                LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 31), 200L, CREATED_AT));
        assertThat(existing.withApplyEndDate(LocalDate.of(2026, 1, 31))).isEqualTo(new FinanceBudget(ID, GROUP_ID,
                OLD_CATEGORY, USER_ID, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), 100L, CREATED_AT));
    }

    @Test
    void 거래는_입력_필드만_커맨드로_바꾼다() {
        var existing = new FinanceTransaction(ID, GROUP_ID, OLD_CATEGORY, USER_ID,
                LocalDate.of(2026, 1, 1), 100L, "m", CREATED_AT);
        var command = new FinanceTransactionCommand(NEW_CATEGORY, LocalDate.of(2026, 2, 1), 200L, null);

        assertThat(existing.with(command)).isEqualTo(new FinanceTransaction(ID, GROUP_ID, NEW_CATEGORY, USER_ID,
                LocalDate.of(2026, 2, 1), 200L, null, CREATED_AT));
    }

    @Test
    void 자산_기록은_입력_필드만_커맨드로_바꾼다() {
        UUID oldAccount = UUID.randomUUID();
        var existing = new AssetSnapshot(ID, GROUP_ID, OLD_CATEGORY, oldAccount, USER_ID, LocalDate.of(2026, 1, 1),
                AssetClass.CASH, Market.DOMESTIC, "s", "m", 100L, CREATED_AT);
        var command = new AssetSnapshotCommand(NEW_CATEGORY, null, LocalDate.of(2026, 2, 1),
                AssetClass.EQUITY, Market.GLOBAL, "s2", "m2", 200L);

        assertThat(existing.with(command)).isEqualTo(new AssetSnapshot(ID, GROUP_ID, NEW_CATEGORY, null, USER_ID,
                LocalDate.of(2026, 2, 1), AssetClass.EQUITY, Market.GLOBAL, "s2", "m2", 200L, CREATED_AT));
    }

    @Test
    void 카테고리는_이름과_정렬만_바꾸고_부모와_타입은_커맨드를_무시한다() {
        UUID parentId = UUID.randomUUID();
        var existing = new FinanceCategory(ID, GROUP_ID, parentId, USER_ID, FinanceCategory.Type.EXPENSE,
                "old", 1, CREATED_AT);
        var command = new FinanceCategoryCommand(UUID.randomUUID(), FinanceCategory.Type.INCOME, "new", 9);

        assertThat(existing.with(command)).isEqualTo(new FinanceCategory(ID, GROUP_ID, parentId, USER_ID,
                FinanceCategory.Type.EXPENSE, "new", 9, CREATED_AT));
    }

    @Test
    void 카테고리명과_계좌명은_앞뒤_공백을_뗀다() {
        // L13: "식비"와 "식비 "가 같은 부모 아래 이름 유니크를 피하지 못하게 — 입력 경로와 무관하게 커맨드 한 곳에서
        assertThat(new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, " 식비\u3000", 1).name()).isEqualTo("식비");
        assertThat(new FinanceAccountCommand(FinanceAccount.Type.BANK, "  생활비 통장 ", null, null, null, null).name()).isEqualTo("생활비 통장");
    }
}
