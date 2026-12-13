package com.kista.tradingcore.trading.application.event;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.OrderPreviewWarning;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 개장 전 부족 경고 — 개장 배치(22:00) 전에 미리보기와 같은 판정으로 계좌별 부족을 모아 사용자에게 알린다(조회 전용, 주문 경로와 무관)
public record PreOpenShortageWarningEvent(
        UUID userId,             // 알림 수신자(계좌 소유자)
        String accountNickname,  // 알림 표기
        LocalDate tradeDate,     // 오늘 밤 개장 배치의 KST 거래일
        List<Line> lines         // 부족 항목 — 비어 있으면 발행하지 않는다
) {
    public PreOpenShortageWarningEvent {
        lines = List.copyOf(lines);
    }

    // 부족 한 줄 — 계좌 예수금처럼 계좌 단위 경고는 strategyType·ticker가 null
    public record Line(StrategyType strategyType, StrategyTicker ticker, OrderPreviewWarning.Code code, String detail) {
        public boolean accountWide() {
            return ticker == null;
        }
    }
}
