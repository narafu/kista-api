package com.kista.tradingcore.broker.domain.model;

import org.springframework.modulith.NamedInterface;

// 증권사 외부 API 호출 실패의 벤더 중립 상위 타입 — 소비자(trading 등)는 Toss 등 구체 예외를 몰라도 이 타입 하나로 catch한다(503 매핑)
@NamedInterface("api")
public abstract class BrokerApiException extends RuntimeException {

    private final String vendorLabel; // 응답 title·로그용 벤더 표기("Toss" 등)
    private final boolean rejected;   // 증권사가 요청을 접수하지 않았음이 확실(송신 전 실패·명시 거부) — false면 결과 불명
    private final boolean insufficientFunds; // 확정 거절 중 어댑터가 잔고·가능수량 부족 코드로 식별한 경우(rejected의 하위 분류)

    protected BrokerApiException(String vendorLabel, String message, Throwable cause) {
        this(vendorLabel, message, cause, false);
    }

    protected BrokerApiException(String vendorLabel, String message, Throwable cause, boolean rejected) {
        this(vendorLabel, message, cause, rejected, false);
    }

    protected BrokerApiException(String vendorLabel, String message, Throwable cause, boolean rejected,
                                 boolean insufficientFunds) {
        super(message, cause);
        this.insufficientFunds = insufficientFunds;
        this.vendorLabel = vendorLabel;
        this.rejected = rejected;
    }

    // 주문 접수 실패의 확정 거절 판정 SSOT(첫 전송용, 재요청은 isOrderRefusal) — 자격증명·토큰 한도 예외는 토큰 발급 단계(송신 전)라 타입으로 확정 거절
    public static boolean isRejection(Throwable e) {
        return (e instanceof BrokerApiException b && b.rejected)
                || e instanceof BrokerCredentialException
                || e instanceof BrokerRateLimitException;
    }

    // 같은 멱등키 재요청의 거절 판정 — 증권사가 주문 내용을 업무 규칙으로 거부한 응답만. 토큰·한도·송신 전 실패는
    // 재요청이 처리되지 않았다는 뜻일 뿐, 이미 접수됐을 수 있는 원 주문의 결과가 아니다
    public static boolean isOrderRefusal(Throwable e) {
        return e instanceof BrokerApiException b && b.rejected && b.orderRefused();
    }

    // 증권사가 주문 내용을 거부했음을 어댑터가 응답 코드로 식별했는지 — 멱등키 재요청을 지원하는 벤더만 재정의한다
    protected boolean orderRefused() {
        return false;
    }

    // 잔고·가능수량 부족 확정 거절 판정 — BUY(예수금)·SELL(보유 수량) 공통
    public static boolean isInsufficientFundsRejection(Throwable e) {
        return e instanceof BrokerApiException b && b.rejected && b.insufficientFunds;
    }

    public boolean isInsufficientFunds() {
        return rejected && insufficientFunds;
    }

    public String vendorLabel() {
        return vendorLabel;
    }
}
