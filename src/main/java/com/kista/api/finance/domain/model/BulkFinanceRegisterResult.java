package com.kista.api.finance.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.NamedInterface;

import java.util.List;

// 항목별 성공/실패를 구분 반환 — 한 항목 실패가 전체를 막지 않음. 실패는 (종류, 요청 내 순번, 코드, 문구)로 구조화한다
public record BulkFinanceRegisterResult(
        int assetSuccessCount,
        int transactionSuccessCount,
        List<FailedItem> failedItems
) {
    public BulkFinanceRegisterResult {
        failedItems = List.copyOf(failedItems);
    }

    // 실패한 항목 하나(응답에 그대로 실린다)
    @NullMarked
    @Schema(name = "BulkFailedItem")
    public record FailedItem(
            @Schema(description = "항목 종류(메타 financeBulkItemKinds) — ASSET이면 요청 assets, TRANSACTION이면 transactions")
            Kind kind,
            @Schema(description = "요청 배열 안 순번(0부터)", example = "0")
            int index,
            @Schema(description = "실패 사유 코드 — MONTH_CLOSED·ACCESS_DENIED·INVALID는 문구가 도메인 사유, NOT_FOUND·FAILED는 고정 문구")
            FailureCode code,
            @Schema(description = "사용자에게 보일 문구(내부 정보 없음)")
            String message
    ) {
        // 하위 호환 문구(failures) — "자산 1번째: …"(사람이 읽는 순번은 1부터)
        public String legacyText() {
            return kind.getLabel() + " " + (index + 1) + "번째: " + message;
        }
    }

    // 하위 호환 failures — 문구 목록(새 클라이언트는 failedItems를 쓴다)
    public List<String> failures() {
        return failedItems.stream().map(FailedItem::legacyText).toList();
    }

    @Getter
    @RequiredArgsConstructor
    @NamedInterface("api")
    public enum Kind {
        ASSET("자산"),
        TRANSACTION("거래");

        private final String label;
    }

    // 실패 사유 분류 — 마감·권한·검증만 도메인 문구를 그대로 싣고, 나머지는 고정 문구다
    @Getter
    @RequiredArgsConstructor
    @NamedInterface("api")
    public enum FailureCode {
        MONTH_CLOSED("마감된 달"),     // 기록 점검이 완료된 달(409 MONTH_CLOSED와 같은 사유)
        ACCESS_DENIED("권한 없음"),    // 쓸 수 없는 카테고리·계좌(403과 같은 사유)
        INVALID("입력 오류"),          // 장부·유형 규칙 위반(400과 같은 사유)
        NOT_FOUND("대상 없음"),        // 카테고리·계좌가 없거나 삭제됨(404와 같은 사유)
        FAILED("처리 실패");           // 그 밖의 오류 — 내부 정보는 싣지 않고 서버 로그로

        private final String label;
    }
}
