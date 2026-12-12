package com.kista.tradingcore.broker.application.port.output;

import java.util.Collection;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

// 계좌 키 교체·계좌 삭제·탈퇴 시 계좌 토큰 캐시를 제거하는 포트 — Meritz DB(broker_tokens)를 지운다.
// Toss는 client_id 키 메모리 캐시라 지울 것이 없다: 새 키는 새 캐시 키이고, 옛 토큰이 거절되면 401 복구가 재발급한다
@NamedInterface("api")
public interface AccountTokenEvictionPort {
    // DB 토큰 하드 삭제 — 호출자 트랜잭션(계좌 삭제·탈퇴)에 합류한다
    void evict(Collection<UUID> accountIds);
}
