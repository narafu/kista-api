package com.kista.tradingcore.broker.domain.model;

import com.kista.shared.platform.text.AccountNumberMasker;
import com.kista.shared.kernel.Broker;

import java.util.UUID;
import org.springframework.modulith.NamedInterface;

// 계좌 자격증명 + 라우팅 키 — account.Account 전체를 broker 포트 시그니처에 노출하지 않기 위한 broker 소유 투영 record
// broker 모듈은 이 파일에서조차 account.Account를 참조하지 않는다 — Account → BrokerAccountRef 변환은 account 쪽(Account.toBrokerRef())이 담당한다
// Broker enum은 shared.kernel 공용 타입(과거 nested 복제는 삭제, record 자체만 own-type으로 존속)
@NamedInterface("api")
public record BrokerAccountRef(
        UUID id,                  // 토큰 캐싱 키
        String appKey,
        String secretKey,
        String accountNo,
        String brokerAccountCode, // TOSS: accountSeq
        Broker broker              // 라우팅 키
) {

    // record 기본 toString은 appKey/secretKey/accountNo를 평문 출력(로그·예외 메시지·단언 실패 메시지) — 마스킹으로 재정의
    @Override
    public String toString() {
        return "BrokerAccountRef[id=" + id + ", broker=" + broker
                + ", accountNo=" + AccountNumberMasker.mask(accountNo)
                + ", appKey=***, secretKey=***]";
    }
}
