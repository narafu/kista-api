package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.adapter.in.web.dto.AssetCheckResponse;
import com.kista.api.finance.adapter.in.web.dto.AssetCompositionResponse;
import com.kista.api.finance.adapter.in.web.dto.AssetSummaryResponse;
import com.kista.api.finance.adapter.in.web.dto.AssetTrendResponse;
import com.kista.api.finance.domain.model.AssetSnapshotAggregates;
import com.kista.api.finance.adapter.in.web.dto.AssetSnapshotListQuery;
import com.kista.api.finance.domain.model.AssetSnapshotListFilter;
import com.kista.api.finance.adapter.in.web.dto.AssetSnapshotRequest;
import org.springdoc.core.annotations.ParameterObject;
import com.kista.api.finance.adapter.in.web.dto.AssetSnapshotResponse;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.shared.platform.page.Items;
import com.kista.api.finance.application.service.AssetSnapshotQueryService;
import com.kista.api.finance.application.service.AssetSnapshotService;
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
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@Tag(name = "재무")
@RestController
@RequestMapping("/api/finance/asset-snapshots")
@RequiredArgsConstructor
public class AssetSnapshotController {

    private final AssetSnapshotService assetSnapshotService;
    private final AssetSnapshotQueryService assetSnapshotQueryService; // 목록·표시 보강·월 요약·추이·구성비·기록 점검

    @Operation(summary = "자산 기록 목록 조회", description = "[전량형: 한 달치 — month 필수] 기준 날짜 최신순(동일하면 id 역순). categoryId는 하위 카테고리를 포함합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "month 누락 또는 형식 오류")
    })
    @GetMapping
    public Items<AssetSnapshotResponse> list(
            @AuthenticationPrincipal UUID userId,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            @ParameterObject AssetSnapshotListQuery query) {
        return Items.of(assetSnapshotQueryService.list(userId, filter(month, query, null)).stream()
                .map(AssetSnapshotResponse::from)
                .toList());
    }

    @Operation(summary = "자산 기록 CSV 내보내기", description = "목록과 같은 필터(month 필수·categoryId·assetClass·market·userId)·순서의 한 달치를 memo(선택, 앞뒤 공백 제거 후 대소문자 무시 부분 일치 — 메모 없는 행 제외, 빈 값은 필터 없음)로 거른 뒤 text/csv(UTF-8 BOM)로 내려줍니다. "
            + "열: 기준일, 카테고리, 계좌, 금융기관, 소유자, 자산군, 시장, 전략, 메모, 금액(원 정수, 금액 숨김과 무관한 원값), 공유(개인·그룹).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "내보내기 성공"),
            @ApiResponse(responseCode = "400", description = "month 누락 또는 형식 오류")
    })
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @AuthenticationPrincipal UUID userId,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            @ParameterObject AssetSnapshotListQuery query,
            @RequestParam(required = false) String memo) {
        // 목록 GET은 월 전량이라 ui가 메모로 거르고, 파일은 화면과 같은 행만 담는다(메모 필터는 서비스)
        List<List<?>> rows = assetSnapshotQueryService.list(userId, filter(month, query, memo)).stream()
                .map(AssetSnapshotResponse::from)
                .<List<?>>map(a -> Arrays.asList(a.entryDate(), a.categoryName(), a.accountName(), a.accountInstitution(),
                        a.accountOwner(), a.assetClass().getLabel(), a.market().getLabel(), a.strategy(), a.memo(), a.amount(),
                        a.groupId() == null ? "개인" : "그룹"))
                .toList();
        return FinanceCsv.response("finance-asset-snapshots-" + month + ".csv",
                List.of("기준일", "카테고리", "계좌", "금융기관", "소유자", "자산군", "시장", "전략", "메모", "금액", "공유"), rows);
    }

    @Operation(summary = "자산 월 요약", description = "month 생략 시 가장 최근 기록 월. 직전 기록 월 요약(previous)을 함께 반환합니다.")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping("/summary")
    public AssetSummaryResponse summary(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return AssetSummaryResponse.from(assetSnapshotQueryService.summary(userId, month));
    }

    @Operation(summary = "자산 추이", description = "기록 월 중 endMonth 이하의 최근 months개를 월 오름차순으로 반환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "months가 1 미만")
    })
    @GetMapping("/trend")
    public AssetTrendResponse trend(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false) Integer months,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth endMonth) {
        return AssetTrendResponse.from(assetSnapshotQueryService.trend(userId, months, endMonth));
    }

    @Operation(summary = "자산 구성비", description = "basis=CATEGORY(대출 포함 루트 카테고리 — 고정 L1 4개 뒤에 사용자가 만든 루트) 또는 ASSET_CLASS(대출 제외 자산군)")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 basis 또는 months")
    })
    @GetMapping("/composition")
    public AssetCompositionResponse composition(
            @AuthenticationPrincipal UUID userId,
            @RequestParam AssetSnapshotAggregates.Basis basis,
            @RequestParam(required = false) Integer months,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth endMonth) {
        return AssetCompositionResponse.from(assetSnapshotQueryService.composition(userId, basis, months, endMonth));
    }

    @Operation(summary = "월별 기록 점검", description = "누락 루트 카테고리(고정 L1 4개와 사용자가 만든 활성 루트)·전월 대비 누락 계좌·기준일별 건수를 반환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "month 누락 또는 형식 오류")
    })
    @GetMapping("/check")
    public AssetCheckResponse check(
            @AuthenticationPrincipal UUID userId,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return AssetCheckResponse.from(assetSnapshotQueryService.check(userId, month));
    }

    @Operation(summary = "자산 기록 등록")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "등록 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패, 그룹 기록에 쓸 수 없는 카테고리·계좌, 자산 카테고리 아님, 소속 그룹 없음)"),
            @ApiResponse(responseCode = "403", description = "쓸 수 없는 카테고리·계좌(내 장부 것이 아님)"),
            @ApiResponse(responseCode = "404", description = "카테고리 또는 계좌를 찾을 수 없음(삭제 포함)"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @PostMapping
    public ResponseEntity<AssetSnapshotResponse> create(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false, defaultValue = "false") boolean shareToGroup,
            @Valid @RequestBody AssetSnapshotRequest request) {
        AssetSnapshot saved = assetSnapshotService.create(userId, shareToGroup, request.toCommand());
        return ResponseEntity.created(URI.create("/api/finance/asset-snapshots/" + saved.id()))
                .body(AssetSnapshotResponse.from(assetSnapshotQueryService.view(saved)));
    }

    @Operation(summary = "자산 기록 수정")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패, 그룹 기록에 쓸 수 없는 카테고리·계좌)"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음(내 장부의 기록·카테고리·계좌가 아님)"),
            @ApiResponse(responseCode = "404", description = "자산 기록·카테고리·계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @PutMapping("/{id}")
    public AssetSnapshotResponse update(
            @Parameter(description = "자산 기록 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody AssetSnapshotRequest request) {
        return AssetSnapshotResponse.from(assetSnapshotQueryService.view(assetSnapshotService.update(id, userId, request.toCommand())));
    }

    @Operation(summary = "자산 기록 그룹 공유 전환", description = "개인 소유 자산 기록을 소유자의 현재 그룹으로 공유 전환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "전환 성공"),
            @ApiResponse(responseCode = "400", description = "소속 그룹 없음 또는 그룹에 쓸 수 없는 카테고리·계좌"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아니거나 내 장부의 기록이 아님"),
            @ApiResponse(responseCode = "404", description = "자산 기록 또는 연결 계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @PatchMapping("/{id}/share")
    public AssetSnapshotResponse share(
            @Parameter(description = "자산 기록 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return AssetSnapshotResponse.from(assetSnapshotQueryService.view(assetSnapshotService.shareToGroup(id, userId)));
    }

    @Operation(summary = "자산 기록 그룹 공유 해제", description = "그룹 공유 자산 기록을 개인 소유로 되돌립니다. 같은 그룹 멤버면 누구든 가능하지만, 입력한 사람이 그룹을 떠난 항목은 해제할 수 없습니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "자산 기록을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED), 입력자가 그룹을 떠났음")
    })
    @PatchMapping("/{id}/unshare")
    public AssetSnapshotResponse unshare(
            @Parameter(description = "자산 기록 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return AssetSnapshotResponse.from(assetSnapshotQueryService.view(assetSnapshotService.unshare(id, userId)));
    }

    @Operation(summary = "자산 기록 삭제")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "자산 기록을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED)")
    })
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "자산 기록 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        assetSnapshotService.delete(id, userId);
    }

    @Operation(summary = "자산 기록 삭제 실행 취소", description = "삭제한 자산 기록을 되살립니다. 삭제와 같은 접근·마감월 검사를 거칩니다. 이미 활성이면 그대로 204입니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "복구 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "자산 기록을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "기록 점검이 완료된 달(MONTH_CLOSED) 또는 연결된 계좌가 삭제됨·입력자가 탈퇴함(RESTORE_BLOCKED)")
    })
    @PostMapping("/{id}/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(
            @Parameter(description = "자산 기록 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        assetSnapshotService.restore(id, userId);
    }

    // 목록·내보내기 공용 조회 조건
    private static AssetSnapshotListFilter filter(YearMonth month, AssetSnapshotListQuery query, String memo) {
        return new AssetSnapshotListFilter(month, query.categoryId(), query.assetClass(), query.market(), query.userId(), memo);
    }
}
