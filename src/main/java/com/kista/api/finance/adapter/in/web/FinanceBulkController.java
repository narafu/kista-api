package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.adapter.in.web.dto.AssetSnapshotRequest;
import com.kista.api.finance.adapter.in.web.dto.BulkFinanceRegisterRequest;
import com.kista.api.finance.adapter.in.web.dto.FinanceTransactionRequest;
import com.kista.api.finance.adapter.in.web.dto.BulkFinanceRegisterResponse;
import com.kista.api.finance.adapter.in.web.dto.BulkRegisterPreviewResponse;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.application.service.BulkFinanceRegisterService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

@Tag(name = "재무")
@RestController
@RequestMapping("/api/finance/bulk-register")
@RequiredArgsConstructor
public class FinanceBulkController {

    private final BulkFinanceRegisterService bulkFinanceRegisterService;

    @Operation(summary = "가계부 일괄 등록", description = "자산/수입/소비/저축 기록 여러 건을 한 번에 등록합니다 (항목별 날짜는 요청 값 그대로 사용).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "등록 처리 완료 (항목별 성공/실패는 응답 본문 failedItems 참고)"),
            @ApiResponse(responseCode = "400", description = "요청 검증 실패(항목의 길이·금액·날짜·null 항목, 500건 초과) 또는 그룹 공유인데 소속 그룹 없음")
    })
    @PostMapping
    public BulkFinanceRegisterResponse register(
            @AuthenticationPrincipal UUID userId,
            @Parameter(description = "생성 후 소유자의 현재 그룹으로 공유 전환 (기본 false, 무그룹 유저가 true면 400)")
            @RequestParam(required = false, defaultValue = "false") boolean shareToGroup,
            @Valid @RequestBody BulkFinanceRegisterRequest request) {
        List<AssetSnapshotCommand> assets = request.assets() == null ? List.of() : request.assets().stream()
                .map(AssetSnapshotRequest::toCommand).toList();
        List<FinanceTransactionCommand> transactions = request.transactions() == null ? List.of() : request.transactions().stream()
                .map(FinanceTransactionRequest::toCommand).toList();
        BulkFinanceRegisterResult result = bulkFinanceRegisterService.register(userId, shareToGroup, assets, transactions);
        return BulkFinanceRegisterResponse.from(result);
    }

    @Operation(summary = "가계부 일괄 등록 미리보기", description = "소스월의 자산·수입·소비·저축 기록을 카테고리 계층 그룹 트리로 묶어 반환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "sourceMonth 형식 오류")
    })
    @GetMapping("/preview")
    public BulkRegisterPreviewResponse preview(
            @AuthenticationPrincipal UUID userId,
            @Parameter(description = "복사 원본 월 (yyyy-MM)", example = "2026-07") @RequestParam YearMonth sourceMonth) {
        return BulkRegisterPreviewResponse.from(bulkFinanceRegisterService.preview(userId, sourceMonth));
    }
}
