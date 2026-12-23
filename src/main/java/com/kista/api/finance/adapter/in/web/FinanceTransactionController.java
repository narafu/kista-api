package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.adapter.in.web.dto.BudgetProgressResponse;
import com.kista.api.finance.adapter.in.web.dto.FlowSummaryResponse;
import com.kista.api.finance.adapter.in.web.dto.FlowTrendResponse;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceTransactionListFilter;
import com.kista.api.finance.domain.model.FinanceTransactionSort;
import com.kista.api.finance.domain.model.FlowPeriod;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import com.kista.api.finance.adapter.in.web.dto.FinanceTransactionListQuery;
import com.kista.api.finance.adapter.in.web.dto.FinanceTransactionRequest;
import com.kista.api.finance.adapter.in.web.dto.FinanceTransactionResponse;
import com.kista.api.finance.application.service.FinanceFlowQueryService;
import com.kista.api.finance.application.service.FinanceTransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Tag(name = "재무")
@RestController
@RequestMapping("/api/finance/transactions")
@RequiredArgsConstructor
public class FinanceTransactionController {

    private final FinanceTransactionService financeTransactionService;
    private final FinanceFlowQueryService financeFlowQueryService; // 요약·추이·예산 대비 실적
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    @Operation(summary = "거래내역 목록 조회", description = "[페이지형] sort=<field>,<asc|desc>(field는 transactionDate|category|memo|amount, 방향 필수, 생략 시 transactionDate,desc, 동순위는 id 같은 방향). "
            + "category 정렬은 카테고리 이름, memo·category 정렬에서 값 없는 행은 방향과 무관하게 맨 뒤. "
            + "categoryId는 하위 카테고리 포함, type은 카테고리 유형(INCOME·EXPENSE·SAVING). "
            + "기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. "
            + "커서는 불투명 문자열이며 같은 sort로만 이어 받을 수 있습니다. 운영 거래가 수백 건 규모라 별도 인덱스 없이 조회합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 파라미터(sort·cursor 형식, type=ASSET)")
    })
    @GetMapping
    public CursorPage<FinanceTransactionResponse> list(
            @AuthenticationPrincipal UUID userId,
            @ParameterObject DateRangeQuery period,
            @ParameterObject FinanceTransactionListQuery query,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        return financeTransactionService.list(userId, filter(period, query),
                        FinanceTransactionSort.parse(query.sort()), PageQuery.of(cursor, size))
                .map(FinanceTransactionResponse::from);
    }

    @Operation(summary = "거래내역 CSV 내보내기", description = "목록과 같은 필터·정렬(range·from·to·type·categoryId·memo·userId·sort)의 전 건을 text/csv(UTF-8 BOM)로 내려줍니다. "
            + "열: 거래일, 유형, 카테고리, 금액(원 정수 절대값, 금액 숨김과 무관한 원값), 메모, 공유(개인·그룹). "
            + "파일명: finance-transactions[-유형 소문자][-시작일~종료일].csv(예: finance-transactions-expense-2026-01-01~2026-08-31.csv, 기간 경계가 없는 쪽은 비움, range는 시작일로 풀린다).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "내보내기 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 파라미터(sort 형식, type=ASSET, range와 from·to 혼용)")
    })
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @AuthenticationPrincipal UUID userId,
            @ParameterObject DateRangeQuery period,
            @ParameterObject FinanceTransactionListQuery query) {
        FinanceTransactionListFilter filter = filter(period, query);
        List<List<?>> rows = financeTransactionService.export(userId, filter,
                        FinanceTransactionSort.parse(query.sort())).stream()
                .<List<?>>map(r -> Arrays.asList(r.transaction().transactionDate(),
                        r.categoryType() == null ? null : r.categoryType().getLabel(),
                        r.categoryName(), r.transaction().amount(), r.transaction().memo(),
                        r.transaction().groupId() == null ? "개인" : "그룹"))
                .toList();
        return FinanceCsv.response(exportFilename(filter), List.of("거래일", "유형", "카테고리", "금액", "메모", "공유"), rows);
    }

    // 내보내기 파일명 — 유형·기간을 담는다: finance-transactions[-유형 소문자][-시작일~종료일].csv (경계가 없는 쪽은 비움)
    static String exportFilename(FinanceTransactionListFilter filter) {
        StringBuilder name = new StringBuilder("finance-transactions");
        if (filter.type() != null) {
            name.append('-').append(filter.type().name().toLowerCase(Locale.ROOT));
        }
        if (filter.from() != null || filter.to() != null) {
            name.append('-').append(filter.from() == null ? "" : filter.from()).append('~').append(filter.to() == null ? "" : filter.to());
        }
        return name.append(".csv").toString();
    }

    // 목록·내보내기 공용 필터 — 기간 프리셋은 서버 KST 오늘 기준으로 해석
    private FinanceTransactionListFilter filter(DateRangeQuery period, FinanceTransactionListQuery query) {
        var bounds = period.resolve(LocalDate.now(clock));
        return new FinanceTransactionListFilter(bounds.from(), bounds.to(), query.type(), query.categoryId(), query.memo(), query.userId());
    }

    @Operation(summary = "거래 기간 요약", description = "수입·소비·저축 한 유형의 합계·건수·전월/전년 비교·월평균. 기준일은 서버 KST 오늘입니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 파라미터(type=ASSET 등)")
    })
    @GetMapping("/summary")
    public FlowSummaryResponse summary(
            @AuthenticationPrincipal UUID userId,
            @RequestParam FinanceCategory.Type type,
            @RequestParam FlowPeriod.Mode mode,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return FlowSummaryResponse.from(financeFlowQueryService.summary(userId, type, new FlowPeriod(month, mode)));
    }

    @Operation(summary = "거래 추이", description = "월간은 월별, 연간은 연도별 합계와 루트 카테고리별 합계. range 생략 시 가장 오래된 거래부터 전체.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 파라미터(type=ASSET, range<1 등)")
    })
    @GetMapping("/trend")
    public FlowTrendResponse trend(
            @AuthenticationPrincipal UUID userId,
            @RequestParam FinanceCategory.Type type,
            @RequestParam FlowPeriod.Mode mode,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            @RequestParam(required = false) Integer range) {
        return FlowTrendResponse.from(financeFlowQueryService.trend(userId, type, new FlowPeriod(month, mode), range));
    }

    @Operation(summary = "예산 대비 실적", description = "예산 카테고리 트리(소계 포함)와 예산 없는 실적 카테고리.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 파라미터(type=ASSET 등)")
    })
    @GetMapping("/budget-progress")
    public BudgetProgressResponse budgetProgress(
            @AuthenticationPrincipal UUID userId,
            @RequestParam FinanceCategory.Type type,
            @RequestParam FlowPeriod.Mode mode,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return BudgetProgressResponse.from(financeFlowQueryService.budgetProgress(userId, type, new FlowPeriod(month, mode)));
    }

    @Operation(summary = "거래내역 등록")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "등록 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패, 그룹 기록에 쓸 수 없는 카테고리, 소속 그룹 없음)"),
            @ApiResponse(responseCode = "403", description = "쓸 수 없는 카테고리(내 장부 것이 아님)"),
            @ApiResponse(responseCode = "404", description = "카테고리를 찾을 수 없음(삭제 포함)"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @PostMapping
    public ResponseEntity<FinanceTransactionResponse> create(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false, defaultValue = "false") boolean shareToGroup,
            @Valid @RequestBody FinanceTransactionRequest request) {
        var saved = financeTransactionService.create(userId, shareToGroup, request.toCommand());
        return ResponseEntity.created(URI.create("/api/finance/transactions/" + saved.id()))
                .body(FinanceTransactionResponse.from(saved));
    }

    @Operation(summary = "거래내역 수정")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패, 그룹 기록에 쓸 수 없는 카테고리)"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음(내 장부의 기록·카테고리가 아님)"),
            @ApiResponse(responseCode = "404", description = "거래내역 또는 카테고리를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @PutMapping("/{id}")
    public FinanceTransactionResponse update(
            @Parameter(description = "거래내역 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody FinanceTransactionRequest request) {
        return FinanceTransactionResponse.from(financeTransactionService.update(id, userId, request.toCommand()));
    }

    @Operation(summary = "거래내역 그룹 공유 전환", description = "개인 소유 거래내역을 소유자의 현재 그룹으로 공유 전환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "전환 성공"),
            @ApiResponse(responseCode = "400", description = "소속 그룹 없음 또는 그룹에 쓸 수 없는 카테고리"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아니거나 내 장부의 기록이 아님"),
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @PatchMapping("/{id}/share")
    public FinanceTransactionResponse share(
            @Parameter(description = "거래내역 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceTransactionResponse.from(financeTransactionService.shareToGroup(id, userId));
    }

    @Operation(summary = "거래내역 그룹 공유 해제", description = "그룹 공유 거래내역을 개인 소유로 되돌립니다. 같은 그룹 멤버면 누구든 가능하지만, 입력한 사람이 그룹을 떠난 항목은 해제할 수 없습니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED), 입력자가 그룹을 떠났음")
    })
    @PatchMapping("/{id}/unshare")
    public FinanceTransactionResponse unshare(
            @Parameter(description = "거래내역 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceTransactionResponse.from(financeTransactionService.unshare(id, userId));
    }

    @Operation(summary = "거래내역 삭제")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "거래내역 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        financeTransactionService.delete(id, userId);
    }

    @Operation(summary = "거래내역 삭제 실행 취소", description = "삭제한 거래내역을 되살립니다. 삭제와 같은 접근·마감월 검사를 거칩니다. 이미 활성이면 그대로 204입니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "복구 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED) 또는 입력자가 탈퇴함(RESTORE_BLOCKED)")
    })
    @PostMapping("/{id}/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(
            @Parameter(description = "거래내역 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        financeTransactionService.restore(id, userId);
    }
}
