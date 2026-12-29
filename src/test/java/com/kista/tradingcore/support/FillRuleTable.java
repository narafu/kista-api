package com.kista.tradingcore.support;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;

import java.math.BigDecimal;
import java.util.List;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static com.kista.shared.kernel.OrderDirection.SELL;
import static com.kista.shared.kernel.OrderType.LIMIT;
import static com.kista.shared.kernel.OrderType.LIMIT_VWAP;
import static com.kista.shared.kernel.OrderType.LOC;
import static com.kista.shared.kernel.OrderType.MOC;
import static com.kista.shared.kernel.OrderType.MOO;

// 체결 규칙 공용 표 — 백테스트 FillSimulator와 모의계좌 MockBrokerAdapter가 같은 표로 검증된다
// (지침서 03 2-5·9절: broker가 matching에 의존하지 못해 두 벌을 유지하는 대신 같은 표 기반 테스트를 양쪽에 건다)
// 두 구현 모두 전량 체결 또는 미체결만 있다(부분 체결 없음) — 기대값은 체결가 하나, 미체결은 null. 기대값 열이 하나뿐이라 두 구현이 갈리면 한쪽 테스트가 실패한다
public final class FillRuleTable {

    public static final int QUANTITY = 7; // 체결 수량은 주문 수량 그대로여야 한다

    private FillRuleTable() {
    }

    // 표 1행 — 일봉(시가·고가·저가·종가)과 주문, 두 구현이 같아야 하는 기대 체결가(null이면 미체결)
    public record FillCase(String name, OrderType type, OrderDirection direction, BigDecimal limit,
                           BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
                           BigDecimal fill) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static FillCase row(String name, OrderType type, OrderDirection direction, String limit,
                                String open, String high, String low, String close, String fill) {
        return new FillCase(name, type, direction, dec(limit), dec(open), dec(high), dec(low), dec(close), dec(fill));
    }

    private static BigDecimal dec(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    // 지정가는 모두 100.00 — 경계(같다)와 한 틱 위·아래를 본다. 인자 순서: 지정가, 시가, 고가, 저가, 종가, 기대 체결가
    public static final List<FillCase> CASES = List.of(
            // LOC 매수 — 종가 <= 지정가면 종가에 체결, 장중 저가는 보지 않는다
            row("LOC 매수 종가<지정가 체결", LOC, BUY, "100.00", "101.00", "102.00", "99.00", "99.99", "99.99"),
            row("LOC 매수 종가=지정가 체결", LOC, BUY, "100.00", "101.00", "102.00", "99.00", "100.00", "100.00"),
            row("LOC 매수 종가>지정가 미체결", LOC, BUY, "100.00", "101.00", "102.00", "99.00", "100.01", null),
            row("LOC 매수 저가만 지정가 아래 미체결", LOC, BUY, "100.00", "102.00", "103.00", "50.00", "101.00", null),
            // LOC 매도 — 종가 >= 지정가면 종가에 체결, 장중 고가는 보지 않는다
            row("LOC 매도 종가>지정가 체결", LOC, SELL, "100.00", "99.00", "101.00", "98.00", "100.01", "100.01"),
            row("LOC 매도 종가=지정가 체결", LOC, SELL, "100.00", "99.00", "101.00", "98.00", "100.00", "100.00"),
            row("LOC 매도 종가<지정가 미체결", LOC, SELL, "100.00", "99.00", "101.00", "98.00", "99.99", null),
            row("LOC 매도 고가만 지정가 위 미체결", LOC, SELL, "100.00", "98.00", "150.00", "97.00", "99.00", null),
            // MOC — 종가에 체결. 매도와 캡 없는(지정가 없음·0) 매수는 항상 체결, 캡 있는 매수는 종가 지정가로 접수돼 LOC 매수와 같다
            row("MOC 매도 지정가와 무관하게 종가 체결", MOC, SELL, "999.00", "95.00", "96.00", "90.00", "91.00", "91.00"),
            row("MOC 매수 지정가 없음 종가 체결", MOC, BUY, null, "95.00", "110.00", "90.00", "108.00", "108.00"),
            row("MOC 매수 지정가 0 종가 체결", MOC, BUY, "0", "95.00", "110.00", "90.00", "108.00", "108.00"),
            row("MOC 매수 종가<캡 체결", MOC, BUY, "100.00", "95.00", "110.00", "90.00", "99.99", "99.99"),
            row("MOC 매수 종가=캡 체결", MOC, BUY, "100.00", "95.00", "110.00", "90.00", "100.00", "100.00"),
            row("MOC 매수 종가>캡 미체결", MOC, BUY, "100.00", "95.00", "110.00", "90.00", "100.01", null),
            // MOO — 매도와 캡 없는(지정가 없음·0) 매수는 시가에 체결. 캡 있는 매수는 개장 뒤 지정가로 접수돼 LIMIT 매수와 같다
            row("MOO 매도 지정가와 무관하게 시가 체결", MOO, SELL, "999.00", "95.00", "96.00", "90.00", "91.00", "95.00"),
            row("MOO 매수 지정가 없음 시가 체결", MOO, BUY, null, "95.00", "110.00", "90.00", "108.00", "95.00"),
            row("MOO 매수 지정가 0 시가 체결", MOO, BUY, "0", "95.00", "110.00", "90.00", "108.00", "95.00"),
            row("MOO 매수 시가<캡 시가 체결", MOO, BUY, "100.00", "99.99", "110.00", "90.00", "108.00", "99.99"),
            row("MOO 매수 시가=캡 캡 체결", MOO, BUY, "100.00", "100.00", "110.00", "90.00", "108.00", "100.00"),
            row("MOO 매수 시가>캡 저가<=캡 캡 체결", MOO, BUY, "100.00", "100.01", "110.00", "90.00", "95.00", "100.00"),
            row("MOO 매수 저가>캡 미체결", MOO, BUY, "100.00", "101.00", "110.00", "100.01", "105.00", null),
            // LIMIT 매수 — 저가 <= 지정가면 체결, 체결가 min(지정가, 시가)
            row("LIMIT 매수 저가<지정가 지정가 체결", LIMIT, BUY, "100.00", "105.00", "108.00", "99.99", "104.00", "100.00"),
            row("LIMIT 매수 저가=지정가 지정가 체결", LIMIT, BUY, "100.00", "105.00", "108.00", "100.00", "104.00", "100.00"),
            row("LIMIT 매수 저가>지정가 미체결", LIMIT, BUY, "100.00", "105.00", "108.00", "100.01", "104.00", null),
            row("LIMIT 매수 시가=지정가 지정가 체결", LIMIT, BUY, "100.00", "100.00", "108.00", "99.00", "104.00", "100.00"),
            row("LIMIT 매수 시가<지정가(갭하락) 시가 체결", LIMIT, BUY, "100.00", "95.00", "97.00", "94.00", "96.00", "95.00"),
            // LIMIT 매도 — 고가 >= 지정가면 체결, 체결가 max(지정가, 시가)
            row("LIMIT 매도 고가>지정가 지정가 체결", LIMIT, SELL, "100.00", "95.00", "100.01", "94.00", "96.00", "100.00"),
            row("LIMIT 매도 고가=지정가 지정가 체결", LIMIT, SELL, "100.00", "95.00", "100.00", "94.00", "96.00", "100.00"),
            row("LIMIT 매도 고가<지정가 미체결", LIMIT, SELL, "100.00", "95.00", "99.99", "94.00", "96.00", null),
            row("LIMIT 매도 시가=지정가 지정가 체결", LIMIT, SELL, "100.00", "100.00", "101.00", "94.00", "96.00", "100.00"),
            row("LIMIT 매도 시가>지정가(갭상승) 시가 체결", LIMIT, SELL, "100.00", "105.00", "106.00", "103.00", "104.00", "105.00"),
            // LIMIT_VWAP — 마감 30분 전 접수라 장중 터치는 보지 않고 LOC처럼 종가로 판정·체결한다
            row("LIMIT_VWAP 매수 종가<지정가 체결", LIMIT_VWAP, BUY, "100.00", "101.00", "102.00", "99.00", "99.99", "99.99"),
            row("LIMIT_VWAP 매수 종가=지정가 체결", LIMIT_VWAP, BUY, "100.00", "101.00", "102.00", "99.00", "100.00", "100.00"),
            row("LIMIT_VWAP 매수 저가만 지정가 아래 미체결", LIMIT_VWAP, BUY, "100.00", "102.00", "103.00", "50.00", "100.01", null),
            row("LIMIT_VWAP 매도 종가>지정가 체결", LIMIT_VWAP, SELL, "100.00", "99.00", "101.00", "98.00", "100.01", "100.01"),
            row("LIMIT_VWAP 매도 종가=지정가 체결", LIMIT_VWAP, SELL, "100.00", "99.00", "101.00", "98.00", "100.00", "100.00"),
            row("LIMIT_VWAP 매도 고가만 지정가 위 미체결", LIMIT_VWAP, SELL, "100.00", "98.00", "150.00", "97.00", "99.99", null)
    );
}
