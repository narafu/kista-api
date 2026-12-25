package com.kista.tradingcore.trading.application.port.output;

import org.springframework.modulith.NamedInterface;
import com.kista.tradingcore.trading.domain.model.AdminOrderPageQuery;
import com.kista.tradingcore.trading.domain.model.Order;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 다른 모듈(stats·ops)이 읽는 메서드만 공개한다 — trading 안에서는 OrderStore를 직접 쓴다
@NamedInterface("api")
public interface OrderPort {
    // 관리자 전체 주문 keyset 조회 — 필터·커서는 있는 것만, 정렬 trade_date DESC, id DESC
    List<Order> findPageForAdmin(AdminOrderPageQuery query);

    // 기간 내 증권사에 접수됐거나 체결된 주문이 있는 accountId 목록 (이상징후 감지용 N+1 방지)
    List<UUID> findDistinctAccountIdsByTradeDateBetween(LocalDate from, LocalDate to);

    // 유저 기준 체결 주문 조회(filled_quantity > 0 — 취소 전 부분 체결된 CANCELLED 포함) (대시보드 배치 조회 — 모의계좌를 뺀 보유 계좌 전체 합산, 1회 조회)
    List<Order> findFilledByUser(UUID userId, LocalDate from, LocalDate to);
}
