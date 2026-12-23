package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult.FailedItem;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult.FailureCode;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult.Kind;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.Market;
import com.kista.api.finance.domain.model.MonthlyClosing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BulkFinanceRegisterServiceTest {

    private AssetSnapshotService assetSnapshotService;
    private FinanceTransactionService financeTransactionService;
    private FinanceGroupStore financeGroupStore;
    private BulkFinanceRegisterService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        assetSnapshotService = mock(AssetSnapshotService.class);
        financeTransactionService = mock(FinanceTransactionService.class);
        financeGroupStore = mock(FinanceGroupStore.class);
        service = new BulkFinanceRegisterService(assetSnapshotService, financeTransactionService, financeGroupStore,
                mock(AssetSnapshotStore.class), mock(FinanceTransactionStore.class), mock(FinanceCategoryStore.class), mock(AssetSnapshotQueryService.class));
    }

    private AssetSnapshotCommand asset(String memo) {
        return new AssetSnapshotCommand(
                UUID.randomUUID(), null, LocalDate.of(2026, 8, 1), AssetClass.CASH, Market.DOMESTIC, null, memo, 1000L);
    }

    private FinanceTransactionCommand tx(String memo) {
        return new FinanceTransactionCommand(UUID.randomUUID(), LocalDate.of(2026, 8, 1), 1000L, memo);
    }

    @Test
    void 항목_하나가_실패해도_나머지는_등록된다() {
        AssetSnapshotCommand asset1 = asset("메모1");
        AssetSnapshotCommand asset2 = asset("메모2");

        doThrow(new IllegalArgumentException("카테고리 없음"))
                .when(assetSnapshotService).createCarriedOver(eq(userId), eq(false), argThat(c -> c.memo().equals("메모1")));

        BulkFinanceRegisterResult result = service.register(userId, false, List.of(asset1, asset2), List.of());

        assertThat(result.assetSuccessCount()).isEqualTo(1);
        // 항목 식별은 메모가 아니라 요청 내 순번 — 예전엔 "자산(메모1): …"으로 메모가 비면 "자산(null)"이었다
        assertThat(result.failedItems()).containsExactly(new FailedItem(Kind.ASSET, 0, FailureCode.INVALID, "카테고리 없음"));
        assertThat(result.failures()).containsExactly("자산 1번째: 카테고리 없음");
        verify(assetSnapshotService, times(1)).createCarriedOver(eq(userId), eq(false), argThat(c -> c.memo().equals("메모2")));
    }

    @Test
    void 마감월_항목은_failures로_수집되고_정상월_항목은_등록된다() {
        AssetSnapshotCommand closed = asset("마감월자산");
        AssetSnapshotCommand open = asset("정상월자산");

        doThrow(new MonthlyClosing.MonthClosedException("2026-08"))
                .when(assetSnapshotService).createCarriedOver(eq(userId), eq(false), argThat(c -> c.memo().equals("마감월자산")));

        BulkFinanceRegisterResult result = service.register(userId, false, List.of(closed, open), List.of());

        assertThat(result.assetSuccessCount()).isEqualTo(1);
        assertThat(result.failedItems()).singleElement().satisfies(f -> {
            assertThat(f.code()).isEqualTo(FailureCode.MONTH_CLOSED);
            assertThat(f.index()).isZero();
            assertThat(f.message()).contains("기록 점검이 완료된 달");
        });
        verify(assetSnapshotService, times(1)).createCarriedOver(eq(userId), eq(false), argThat(c -> c.memo().equals("정상월자산")));
    }

    @Test
    void shareToGroup_true_그룹소속이면_각_항목을_shareToGroup_true로_생성한다() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        BulkFinanceRegisterResult result = service.register(
                userId, true, List.of(asset("자산1")), List.of(tx("거래1")));

        assertThat(result.assetSuccessCount()).isEqualTo(1);
        assertThat(result.transactionSuccessCount()).isEqualTo(1);
        assertThat(result.failures()).isEmpty();
        verify(assetSnapshotService, times(1)).createCarriedOver(eq(userId), eq(true), any());
        verify(financeTransactionService, times(1)).create(eq(userId), eq(true), any());
    }

    @Test
    void shareToGroup_true_무그룹유저면_아무것도_생성하지_않고_예외() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.register(userId, true, List.of(asset("자산1")), List.of(tx("거래1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("소속된 그룹이 없습니다.");

        verify(assetSnapshotService, never()).createCarriedOver(any(), anyBoolean(), any());
        verify(financeTransactionService, never()).create(any(), anyBoolean(), any());
    }

    @Test
    void shareToGroup_false면_그룹조회없이_개인소유로_등록된다() {
        BulkFinanceRegisterResult result = service.register(userId, false, List.of(asset("자산1")), List.of());

        assertThat(result.assetSuccessCount()).isEqualTo(1);
        verify(assetSnapshotService, times(1)).createCarriedOver(eq(userId), eq(false), any());
        verify(financeGroupStore, never()).findCurrentGroupId(any());
    }

    @Test
    void 한_항목의_create가_실패해도_나머지_거래는_등록되고_failures로_수집된다() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        doThrow(new IllegalStateException("이미 다른 그룹에 공유된 항목입니다"))
                .when(financeTransactionService).create(eq(userId), eq(true), argThat(c -> c.memo().equals("거래1")));

        BulkFinanceRegisterResult result = service.register(
                userId, true, List.of(), List.of(tx("거래1"), tx("거래2")));

        assertThat(result.transactionSuccessCount()).isEqualTo(1);
        assertThat(result.failedItems()).containsExactly(
                new FailedItem(Kind.TRANSACTION, 0, FailureCode.INVALID, "이미 다른 그룹에 공유된 항목입니다"));
    }

    @Test
    void 권한_없음은_도메인_문구를_싣고_없음과_DB_오류는_내부_정보_없는_고정_문구다() {
        // 거래 0번: 권한(403 사유) / 1번: 없는 카테고리(id 실린 문구) / 2번: DB 오류(SQL·테이블명 실린 문구) / 3번: 성공
        doThrow(new SecurityException("카테고리에 대한 접근 권한이 없습니다"))
                .when(financeTransactionService).create(eq(userId), eq(false), argThat(c -> c.memo().equals("권한")));
        doThrow(new java.util.NoSuchElementException("카테고리를 찾을 수 없습니다: 3f2c…"))
                .when(financeTransactionService).create(eq(userId), eq(false), argThat(c -> c.memo().equals("없음")));
        doThrow(new org.springframework.dao.DataIntegrityViolationException(
                "ERROR: value too long for type character varying(255) [insert into finance.finance_transactions ...]"))
                .when(financeTransactionService).create(eq(userId), eq(false), argThat(c -> c.memo().equals("DB")));

        BulkFinanceRegisterResult result = service.register(userId, false, List.of(),
                List.of(tx("권한"), tx("없음"), tx("DB"), tx("정상")));

        assertThat(result.transactionSuccessCount()).isEqualTo(1);
        assertThat(result.failedItems()).containsExactly(
                new FailedItem(Kind.TRANSACTION, 0, FailureCode.ACCESS_DENIED, "카테고리에 대한 접근 권한이 없습니다"),
                new FailedItem(Kind.TRANSACTION, 1, FailureCode.NOT_FOUND, "카테고리나 계좌를 찾을 수 없습니다."),
                new FailedItem(Kind.TRANSACTION, 2, FailureCode.FAILED, "등록하지 못했습니다. 잠시 후 다시 시도해 주세요."));
        assertThat(String.join("\n", result.failures())).doesNotContain("finance_transactions", "varying", "3f2c");
    }
}
