package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.BulkFinanceRegisterResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

// 항목별 성공/실패를 구분 반환 — 한 항목 실패가 전체를 막지 않음
public record BulkFinanceRegisterResponse(
        @Schema(description = "등록된 자산 기록 수")
        int assetSuccessCount,
        @Schema(description = "등록된 거래 수")
        int transactionSuccessCount,
        @Schema(description = "실패 문구 목록(하위 호환 — failedItems의 \"자산 1번째: 문구\" 형태). 새 클라이언트는 failedItems를 쓴다")
        List<String> failures,
        @Schema(description = "실패한 항목 — 종류·요청 배열 안 0부터 순번·사유 코드(메타 financeBulkFailureCodes)·사용자용 문구")
        List<BulkFailedItem> failedItems
) {
    public record BulkFailedItem(
            @Schema(description = "항목 종류(메타 financeBulkItemKinds) — ASSET이면 요청 assets, TRANSACTION이면 transactions")
            BulkFinanceRegisterResult.Kind kind,
            @Schema(description = "요청 배열 안 순번(0부터)", example = "0")
            int index,
            @Schema(description = "실패 사유 코드 — MONTH_CLOSED·ACCESS_DENIED·INVALID는 문구가 도메인 사유, NOT_FOUND·FAILED는 고정 문구")
            BulkFinanceRegisterResult.FailureCode code,
            @Schema(description = "사용자에게 보일 문구(내부 정보 없음)")
            String message
    ) {}

    public static BulkFinanceRegisterResponse from(BulkFinanceRegisterResult result) {
        return new BulkFinanceRegisterResponse(result.assetSuccessCount(), result.transactionSuccessCount(), result.failures(),
                result.failedItems().stream().map(f -> new BulkFailedItem(f.kind(), f.index(), f.code(), f.message())).toList());
    }
}
