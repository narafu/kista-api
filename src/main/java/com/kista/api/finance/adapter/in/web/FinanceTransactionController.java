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
import com.kista.api.finance.adapter.in.web.dto.FinanceTransactionRequest;
import com.kista.api.finance.adapter.in.web.dto.FinanceTransactionResponse;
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
import java.util.UUID;

@Tag(name = "재무")
@RestController
@RequestMapping("/api/finance/transactions")
@RequiredArgsConstructor
public class FinanceTransactionController {

    private final FinanceTransactionService financeTransactionService;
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
            @RequestParam(required = false) FinanceCategory.Type type,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) String memo,
            @RequestParam(name = "userId", required = false) UUID filterUserId,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        return financeTransactionService.list(userId, filter(period, type, categoryId, memo, filterUserId),
                        FinanceTransactionSort.parse(sort), PageQuery.of(cursor, size))
                .map(FinanceTransactionResponse::from);
    }

    @Operation(summary = "거래내역 CSV 내보내기", description = "목록과 같은 필터·정렬(range·from·to·type·categoryId·memo·userId·sort)의 전 건을 text/csv(UTF-8 BOM)로 내려줍니다. "
            + "열: 거래일, 유형, 카테고리, 금액(원 정수 절대값, 금액 숨김과 무관한 원값), 메모, 공유(개인·그룹).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "내보내기 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 파라미터(sort 형식, type=ASSET, range와 from·to 혼용)")
    })
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @AuthenticationPrincipal UUID userId,
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) FinanceCategory.Type type,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) String memo,
            @RequestParam(name = "userId", required = false) UUID filterUserId,
            @RequestParam(required = false) String sort) {
        List<List<?>> rows = financeTransactionService.export(userId, filter(period, type, categoryId, memo, filterUserId),
                        FinanceTransactionSort.parse(sort)).stream()
                .<List<?>>map(r -> Arrays.asList(r.transaction().transactionDate(),
                        r.categoryType() == null ? null : r.categoryType().getLabel(),
                        r.categoryName(), r.transaction().amount(), r.transaction().memo(),
                        r.transaction().groupId() == null ? "개인" : "그룹"))
                .toList();
        return FinanceCsv.response("finance-transactions.csv", List.of("거래일", "유형", "카테고리", "금액", "메모", "공유"), rows);
    }

    // 목록·내보내기 공용 필터 — 기간 프리셋은 서버 KST 오늘 기준으로 해석
    private FinanceTransactionListFilter filter(DateRangeQuery period, FinanceCategory.Type type, UUID categoryId,
                                                String memo, UUID filterUserId) {
        var bounds = period.resolve(LocalDate.now(clock));
        return new FinanceTransactionListFilter(bounds.from(), bounds.to(), type, categoryId, memo, filterUserId);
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
        return FlowSummaryResponse.from(financeTransactionService.summary(userId, type, new FlowPeriod(month, mode)));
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
        return FlowTrendResponse.from(financeTransactionService.trend(userId, type, new FlowPeriod(month, mode), range));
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
        return BudgetProgressResponse.from(financeTransactionService.budgetProgress(userId, type, new FlowPeriod(month, mode)));
    }

    @Operation(summary = "거래내역 등록")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "등록 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청")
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
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음")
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
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음")
    })
    @PatchMapping("/{id}/share")
    public FinanceTransactionResponse share(
            @Parameter(description = "거래내역 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceTransactionResponse.from(financeTransactionService.shareToGroup(id, userId));
    }

    @Operation(summary = "거래내역 그룹 공유 해제", description = "그룹 공유 거래내역을 개인 소유로 되돌립니다. 같은 그룹 멤버면 누구든 가능합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음")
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
            @ApiResponse(responseCode = "404", description = "거래내역을 찾을 수 없음")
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
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @PostMapping("/{id}/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(
            @Parameter(description = "거래내역 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        financeTransactionService.restore(id, userId);
    }
}
