package com.kista.tradingcore.trading.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

// 전략 주문 취소 결과 — 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
// credentialFailedCount: failedCount 중 증권사 자격증명 오류(키 만료·철회)로 실패한 건수 — 재시도해도 풀리지 않는다
@Schema(name = "CancelOrdersResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record CancelResult(
        @Schema(description = "취소 접수 성공 건수")
        int cancelledCount,
        @Schema(description = "취소 실패 건수 (이미 체결되었거나 증권사 오류)")
        int failedCount,
        @Schema(description = "취소 실패 중 증권사 자격증명 오류(키 만료·철회) 건수 — 재시도해도 풀리지 않아 계좌 키 재등록 필요")
        int credentialFailedCount
) {

    public CancelResult(int cancelledCount, int failedCount) {
        this(cancelledCount, failedCount, 0);
    }

    // 다시 시도하면 풀릴 수 있는(일시 장애) 실패 건수 — 삭제 차단 판단에 쓴다
    public int retryableFailedCount() {
        return failedCount - credentialFailedCount;
    }
}
