package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.privacy.application.service.PrivacyTradeValidationService;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

// 개장·마감 배치 공용 PRIVACY 기준표 장전 점검 — "저장 시 경고, 장전 시 차단".
// 저장 때 경고로 통과한 기준표(예: 보유 중인데 매도 없음)도 배치 계획 직전 재점검에서 이슈가 있으면 기준표를 쓰지 않는다(null).
// 전략을 배치에서 빼지 않고 기준표만 비우는 이유: "기준표 미수신"과 같은 경로를 타 신규 PRIVACY 주문은 만들지 않되,
// 그날 이미 PLANNED·PLACED된 주문(재개 등)은 그대로 접수·체결 기록·리포트까지 이어지게 하기 위해서다.
@Slf4j
@Component
@RequiredArgsConstructor
class PrivacyBaseGuard {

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
