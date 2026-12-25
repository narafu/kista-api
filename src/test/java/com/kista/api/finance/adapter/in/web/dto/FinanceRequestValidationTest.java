package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAmount;
import com.kista.api.finance.domain.model.FinanceBudgetCommand;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.Market;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 요청 검증이 DB 컬럼 길이·금액 상한·날짜 범위와 맞는다 — 넘는 값이 DB 오류(500)가 아니라 400 필드 거절이 되게
@DisplayName("가계부 요청 DTO 검증")
class FinanceRequestValidationTest {

    private static jakarta.validation.ValidatorFactory factory;
    private static Validator validator;

    private static final UUID CATEGORY = UUID.randomUUID();
    private static final LocalDate DATE = LocalDate.of(2026, 8, 1);

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static List<String> rejected(Object request) {
        return validator.validate(request).stream().map(ConstraintViolation::getPropertyPath).map(Object::toString).sorted().toList();
    }

    private static String chars(int n) {
        return "가".repeat(n);
    }

    private static AssetSnapshotCommand asset(LocalDate date, String strategy, String memo, long amount) {
        return new AssetSnapshotCommand(CATEGORY, null, date, AssetClass.EQUITY, Market.GLOBAL, strategy, memo, amount);
    }

    private static FinanceTransactionCommand tx(LocalDate date, long amount, String memo) {
        return new FinanceTransactionCommand(CATEGORY, date, amount, memo);
    }

    @Test
    @DisplayName("자산: strategy 50자·memo 255자까지, 금액 1조 미만, 기준일 1900~2100")
    void asset() {
        assertThat(rejected(asset(DATE, chars(50), chars(255), FinanceAmount.MAX))).isEmpty();
        assertThat(rejected(asset(DATE, chars(51), chars(256), FinanceAmount.MAX + 1)))
                .containsExactly("amount", "memo", "strategy");
        assertThat(rejected(asset(LocalDate.of(202, 8, 1), null, null, 0))).containsExactly("entryDate");
        assertThat(rejected(asset(LocalDate.of(2101, 1, 1), null, null, 0))).containsExactly("entryDate");
        assertThat(rejected(asset(LocalDate.of(1900, 1, 1), null, null, 0))).isEmpty();
        assertThat(rejected(asset(LocalDate.of(2100, 12, 31), null, null, 0))).isEmpty();
    }

    @Test
    @DisplayName("거래: 금액 1조 미만, 거래일 1900~2100, memo 255자")
    void transaction() {
        assertThat(rejected(tx(DATE, FinanceAmount.MAX, chars(255)))).isEmpty();
        assertThat(rejected(tx(LocalDate.of(1899, 12, 31), FinanceAmount.MAX + 1, chars(256))))
                .containsExactly("amount", "memo", "transactionDate");
    }

    @Test
    @DisplayName("예산: 월 금액 1조 미만, 적용 시작·종료일 1900~2100")
    void budget() {
        assertThat(rejected(new FinanceBudgetCommand(CATEGORY, DATE, null, FinanceAmount.MAX))).isEmpty();
        assertThat(rejected(new FinanceBudgetCommand(CATEGORY, LocalDate.of(202, 1, 1), LocalDate.of(2101, 1, 31), FinanceAmount.MAX + 1)))
                .containsExactly("amount", "applyEndDate", "applyStartDate");
    }

    @Test
    @DisplayName("계좌: 이름 50자·메모 255자·계좌번호 50자(암호문이 512자 컬럼에 든다)")
    void account() {
        assertThat(rejected(new FinanceAccountRequest(FinanceAccount.Type.BANK, chars(50), "1".repeat(50), chars(255), null, null))).isEmpty();
        assertThat(rejected(new FinanceAccountRequest(FinanceAccount.Type.BANK, chars(51), "1".repeat(51), chars(256), null, null)))
                .containsExactly("accountNo", "memo", "name");
    }

    @Test
    @DisplayName("초대 유효 시간은 1~720시간 — 큰 값이 만료 시각 계산 ArithmeticException(500)으로 가지 않는다")
    void invitation() {
        assertThat(rejected(new FinanceGroupInvitationRequest(720))).isEmpty();
        assertThat(rejected(new FinanceGroupInvitationRequest(721))).containsExactly("expiresInHours");
        assertThat(rejected(new FinanceGroupInvitationRequest(Long.MAX_VALUE))).containsExactly("expiresInHours");
    }

    @Test
    @DisplayName("일괄 등록 항목은 단건 요청과 같은 검증을 받고, null 원소는 거절한다")
    void bulk() {
        BulkFinanceRegisterRequest request = new BulkFinanceRegisterRequest(
                Arrays.asList(asset(DATE, chars(51), null, 0), null),
                Arrays.asList(tx(DATE, FinanceAmount.MAX + 1, null), null));

        assertThat(rejected(request)).containsExactly(
                "assets[0].strategy", "assets[1].<list element>", "transactions[0].amount", "transactions[1].<list element>");
    }
}
