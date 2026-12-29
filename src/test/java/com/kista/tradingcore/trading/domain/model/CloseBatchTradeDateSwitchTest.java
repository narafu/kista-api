package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

// 거래일 경계(calendar MarketSessionTimes)와 마감 접수 시작(TradingBatchStep.ORDER_MARGIN)은 같은 시각이어야 한다 —
// 마감 배치가 접수를 시작하는 순간부터 "다음 거래일"이 내일로 넘어간다. calendar는 trading을 참조할 수 없어 이 테스트가 두 상수를 묶는다
class CloseBatchTradeDateSwitchTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 1, 5); // KST 거래일

    @ParameterizedTest(name = "마감 {0} UTC")
    @ValueSource(strings = {"2026-01-04T21:00:00Z", "2026-01-04T18:00:00Z"}) // 정규 마감 06:00 KST, 조기 마감 03:00 KST
    void tradeDateSwitchesExactlyWhenClosePlacementStarts(String closeUtc) {
        Instant closeAt = Instant.parse(closeUtc);
        Optional<MarketSessionTimes> session = Optional.of(new MarketSessionTimes(closeAt.minusSeconds(23_400), closeAt));
        Instant placementStart = closeAt.minus(TradingBatchStep.ORDER_MARGIN);

        assertThat(MarketSessionTimes.nextTradeDate(kst(placementStart.minusNanos(1)), session)).isEqualTo(TODAY);
        assertThat(MarketSessionTimes.nextTradeDate(kst(placementStart), session)).isEqualTo(TODAY.plusDays(1));
    }

    private static ZonedDateTime kst(Instant instant) {
        return instant.atZone(TimeZones.KST);
    }
}
