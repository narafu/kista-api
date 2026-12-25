package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.privacy.application.service.PrivacyTradeValidationService;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.stream.Collectors;

// 개장·마감 배치 공용 PRIVACY 기준표 장전 점검 — "저장 시 경고, 장전 시 차단".
// 저장 때 경고로 통과한 기준표(예: 보유 중인데 매도 없음)도 배치 계획 직전 재점검에서 이슈가 있으면 기준표를 쓰지 않는다(null).
// 전략을 배치에서 빼지 않고 기준표만 비우는 이유: "기준표 미수신"과 같은 경로를 타 신규 PRIVACY 주문은 만들지 않되,
// 그날 이미 PLANNED·PLACED된 주문(재개 등)은 그대로 접수·체결 기록·리포트까지 이어지게 하기 위해서다.
@Slf4j
@Component
@RequiredArgsConstructor
class PrivacyBaseGuard {

    // 전일 종가보다 이 비율 넘게 싼 매도는 OCR 자릿수 오류 등을 의심한다 — 막지 않고 알리기만 하는 운영값
    private static final BigDecimal SELL_PRICE_ALERT_RATIO = new BigDecimal("0.30");

    private final PrivacyTradeValidationService validationService;
    private final ApplicationEventPublisher eventPublisher; // 가드 발동 관리자 알림 (TradingErrorEvent 발행)

    // 이슈가 없으면 base 그대로, 있거나 필요한데(required — PRIVACY 전략 있음) 없으면 관리자 알림 후 null. batchLabel은 알림 문구용 배치 이름
    PrivacyTradeBase screen(PrivacyTradeBase base, boolean required, LocalDate tradeDate, String batchLabel) {
        if (base == null) {
            // 기준표가 없으면 그날 PRIVACY 주문이 통째로 빠진다 — 개장 배치에서 알면 마감 전에 채울 수 있다
            if (required) {
                eventPublisher.publishEvent(new TradingErrorEvent(null,
                        "[PRIVACY] " + batchLabel + " 기준 매매표 없음 — 신규 PRIVACY 주문 생성 skip (거래일 " + tradeDate + ")"));
            }
            return null;
        }
        try {
            PrivacyTradeValidationReport report = validationService.inspect(base);
            if (!report.hasIssues()) return base;
            eventPublisher.publishEvent(new TradingErrorEvent(null,
                    "[PRIVACY] " + batchLabel + " 장전 가드 발동 — 기준 매매표 이상으로 신규 PRIVACY 주문 생성 skip (거래일 " + tradeDate + "): "
                            + report.summary()));
        } catch (RuntimeException e) {
            // 점검 자체가 실패하면 안전하게 차단(fail-closed)
            log.error("PRIVACY 기준 매매표 점검 실패: batchLabel={}, tradeDate={}", batchLabel, tradeDate, e);
            eventPublisher.publishEvent(new TradingErrorEvent(null,
                    "[PRIVACY] " + batchLabel + " 기준 매매표 점검 실패 — 신규 PRIVACY 주문 생성 skip (거래일 " + tradeDate + "): " + e.getMessage()));
        }
        return null;
    }

    // 매도가가 전일 종가보다 크게 낮으면 관리자에게 알린다 — 매수는 가격 캡이 막지만 매도는 하한이 없다. 주문은 막지 않는다
    // 비싼 매도는 체결되지 않을 뿐이고 FIDA가 물려 있는 동안 매일 나오므로 보지 않는다
    void warnLowSellPrices(PrivacyTradeBase base, BigDecimal prevClose, LocalDate tradeDate) {
        if (base == null || prevClose == null || prevClose.signum() <= 0) return;
        BigDecimal floor = prevClose.multiply(BigDecimal.ONE.subtract(SELL_PRICE_ALERT_RATIO));
        String lowPrices = base.trades().stream()
                .filter(t -> t.direction() == OrderDirection.SELL)
                .map(PrivacyTradeBase.PrivacyTrade::price)
                .filter(p -> p.compareTo(floor) < 0)
                .map(Currency.USD::display)
                .collect(Collectors.joining(", "));
        if (lowPrices.isEmpty()) return;
        eventPublisher.publishEvent(new TradingErrorEvent(null,
                "[PRIVACY] 기준 매매표 매도가 확인 필요 (거래일 " + tradeDate + "): " + lowPrices
                        + " — 전일 종가 " + Currency.USD.display(prevClose) + "보다 "
                        + SELL_PRICE_ALERT_RATIO.movePointRight(2).toPlainString() + "% 넘게 낮습니다. 주문은 막지 않았습니다."));
    }

    // 알림 없는 조용한 판정 — 미리보기처럼 반복 호출되는 경로용. base 없음·이슈·점검 실패는 모두 false
    boolean usable(PrivacyTradeBase base) {
        if (base == null) return false;
        try {
            return !validationService.inspect(base).hasIssues();
        } catch (RuntimeException e) {
            log.warn("PRIVACY 기준 매매표 점검 실패(사용 불가 판정): {}", e.getMessage());
            return false;
        }
    }
}
