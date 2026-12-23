package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.BulkFinanceRegisterResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

// 항목별 성공/실패를 구분 반환 — 하위 호환 failures가 결과의 파생값이라 결과 record와 따로 둔다
public record BulkFinanceRegisterResponse(
        @Schema(description = "등록된 자산 기록 수")
        int assetSuccessCount,
        @Schema(description = "등록된 거래 수")
        int transactionSuccessCount,
        @Schema(description = "실패 문구 목록(하위 호환 — failedItems의 \"자산 1번째: 문구\" 형태). 새 클라이언트는 failedItems를 쓴다")
        List<String> failures,
        @Schema(description = "실패한 항목 — 종류·요청 배열 안 0부터 순번·사유 코드(메타 financeBulkFailureCodes)·사용자용 문구")
        List<BulkFinanceRegisterResult.FailedItem> failedItems
) {
    public static BulkFinanceRegisterResponse from(BulkFinanceRegisterResult result) {
        return new BulkFinanceRegisterResponse(result.assetSuccessCount(), result.transactionSuccessCount(), result.failures(),
                result.failedItems());
    }
}
