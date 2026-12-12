package com.kista.tradingcore.broker.domain.model;

// 증권사·시세 호출이 증권사 타입 예외가 아닌 이유로 실패(종가 없음 등) — 요청 잘못이 아니라 상대 시스템 실패라 502
// IllegalStateException 하위인 이유: 검증 POST가 ISE를 200 fieldErrors로 돌려주는 동작을 그대로 둔다
public class BrokerCallFailedException extends IllegalStateException {
    public BrokerCallFailedException(Throwable cause) {
        super("증권사 API 조회에 실패했습니다. 잠시 후 다시 시도할 수 있습니다.", cause);
    }
}
