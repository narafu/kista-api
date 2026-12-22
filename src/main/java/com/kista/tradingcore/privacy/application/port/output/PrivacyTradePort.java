package com.kista.tradingcore.privacy.application.port.output;

import com.kista.tradingcore.privacy.domain.model.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface PrivacyTradePort {
    // FIDA 수신 데이터를 기준 매매표(base) + 주문 명세(orders)로 저장
    // 동일 (tradeDate, ticker)가 이미 존재하면 비교 후 일치 시 created=false, 불일치 시 PrivacyTradeConflictException
    PrivacyTradeSaveResult saveBaseWithOrders(FidaOrderCommand command);

    // 전략 등록/수정 미리보기용 기준가 조회 — 현재 KST 일자 이후의 기준표만 사용
    Optional<PrivacyCurrentBase> findSeedPreviewBase();

    // 당일 기준 매매표 조회 — 미수신 일자면 empty
    Optional<PrivacyTradeBase> findTodayTrade(LocalDate today);

    // 기간 기준 매매표 일괄 조회(백테스트) — KST 거래일 [from, to]에 적용되는 표를 거래일 키로. 미수신 일자는 키 없음
    Map<LocalDate, PrivacyTradeBase> findTradesBetween(LocalDate fromKstTradeDate, LocalDate toKstTradeDate);

    // 관리자 keyset 조회 — 주문 명세 포함, release_date DESC·id DESC. 사이클 경계·연초 재설정 플래그는 종목 전체 이력 기준으로 계산해 채운다
    List<PrivacyTradeBaseView> findPageForAdmin(PrivacyBasePageQuery query);

    // 관리자 단건 조회 — 없으면 NoSuchElementException(→404)
    PrivacyTradeBaseView findByIdOrThrow(UUID id);

    // 관리자 수동 보정 — 마스터 필드(기준가·실현손익·평단가·보유수량) 전체 교체
    PrivacyTradeBaseView updateBase(UUID id, PrivacyBaseUpdateCommand command);

    // 관리자 수동 보정 — 개별 주문 가격·수량 교체 (BUY 주문의 quantity=null은 IllegalArgumentException)
    PrivacyTradeBaseView updateOrder(UUID baseId, UUID orderId, PrivacyOrderUpdateCommand command);

    // 관리자 수동 보정 — 주문 명세 추가
    PrivacyTradeBaseView addOrder(UUID baseId, PrivacyOrderAddCommand command);

    // 관리자 수동 보정 — 주문 명세 삭제 (마지막 1건 삭제 시 IllegalArgumentException)
    PrivacyTradeBaseView deleteOrder(UUID baseId, UUID orderId);
}
