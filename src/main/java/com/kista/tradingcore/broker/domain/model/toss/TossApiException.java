package com.kista.tradingcore.broker.domain.model.toss;

import com.kista.tradingcore.broker.domain.model.BrokerApiException;

import java.util.Set;

// Toss 외부 API 호출 실패 — BrokerApiException으로 503 매핑됨
public class TossApiException extends BrokerApiException {

    // 매수 가능 금액·매도 가능 수량 부족 코드(422)
    private static final Set<String> INSUFFICIENT_FUNDS_CODES = Set.of("insufficient-buying-power", "insufficient-sellable-quantity");
    private static final String REQUEST_IN_PROGRESS = "request-in-progress";           // 409 — 멱등키 원 요청이 아직 처리 중
    private static final String IDEMPOTENCY_KEY_CONFLICT = "idempotency-key-conflict"; // 422 — 같은 키의 다른 원 요청이 이미 있음

    private final String errorCode; // Toss 응답 error.code (없으면 null) — 어댑터가 already-filled 등 분기에 사용
    private final boolean orderRefused; // 주문 내용을 업무 규칙으로 거부한 응답(400·409·422 + error.code)

    public TossApiException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public TossApiException(String message, Throwable cause, boolean rejected) {
        this(message, cause, rejected, false, null, false);
    }

    private TossApiException(String message, Throwable cause, boolean rejected, boolean insufficientFunds,
                             String errorCode, boolean orderRefused) {
        super("Toss", message, cause, rejected, insufficientFunds);
        this.errorCode = errorCode;
        this.orderRefused = orderRefused;
    }

    // 4xx 응답(401·429 제외) 분류 — 증권사가 처리 후 거부한 것(확정 거절)이나, 멱등키 원 요청이 아직 처리 중이면 결과 불명
    public static TossApiException clientError(int status, String errorCode, String message, Throwable cause) {
        boolean inProgress = status == 409 && REQUEST_IN_PROGRESS.equals(errorCode);
        boolean insufficientFunds = status == 422 && errorCode != null && INSUFFICIENT_FUNDS_CODES.contains(errorCode);
        // 코드 없는 응답과 403 등 접근 거부는 주문 내용을 심사한 결과로 보지 않는다
        boolean orderRefused = errorCode != null && !inProgress && !IDEMPOTENCY_KEY_CONFLICT.equals(errorCode)
                && (status == 400 || status == 409 || status == 422);
        return new TossApiException(message, cause, !inProgress, insufficientFunds, errorCode, orderRefused);
    }

    // 증권사가 접수하지 않았음이 확실한 실패(송신 전 실패·응답 거부)
    public static TossApiException rejected(String message, Throwable cause) {
        return new TossApiException(message, cause, true);
    }

    @Override
    protected boolean orderRefused() {
        return orderRefused;
    }

    public String errorCode() {
        return errorCode;
    }
}
