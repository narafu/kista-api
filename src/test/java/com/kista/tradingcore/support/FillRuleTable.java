package com.kista.tradingcore.support;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static com.kista.shared.kernel.OrderDirection.SELL;
import static com.kista.shared.kernel.OrderType.LIMIT;
import static com.kista.shared.kernel.OrderType.LOC;
import static com.kista.shared.kernel.OrderType.MOC;
import static com.kista.shared.kernel.OrderType.MOO;

// 체결 규칙 공용 표 — 백테스트 FillSimulator와 모의계좌 MockBrokerAdapter가 같은 표로 검증된다
// (지침서 03 2-5·9절: broker가 matching에 의존하지 못해 두 벌을 유지하는 대신 같은 표 기반 테스트를 양쪽에 건다)
// 두 구현 모두 전량 체결 또는 미체결만 있다(부분 체결 없음) — 기대값은 체결가 하나, 미체결은 null
// LIMIT_VWAP은 뺐다 — 체결 규칙을 바꾸는 예정 브랜치(cf7906505)가 들어온 뒤 그 규칙으로 행을 더한다
public final class FillRuleTable {

    public static final int QUANTITY = 7; // 체결 수량은 주문 수량 그대로여야 한다

    private FillRuleTable() {
    }

    // 표 1행 — 일봉(시가·고가·저가·종가)과 주문, 구현별 기대 체결가(null이면 미체결)
    // 두 구현이 같은 행은 backtestFill == mockFill. 다른 행은 divergent=true로 표시하고 지금 동작을 그대로 적는다
    public record FillCase(String name, OrderType type, OrderDirection direction, BigDecimal limit,
                           BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
                           BigDecimal backtestFill, BigDecimal mockFill) {

        public boolean divergent() {
            return backtestFill == null ? mockFill != null : mockFill == null || backtestFill.compareTo(mockFill) != 0;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    // 두 구현이 같은 결과여야 하는 행
    private static FillCase same(String name, OrderType type, OrderDirection direction, String limit,
                                 String open, String high, String low, String close, String fill) {
        return new FillCase(name, type, direction, dec(limit), dec(open), dec(high), dec(low), dec(close), dec(fill), dec(fill));
    }

    // 두 구현이 지금 다르게 판정하는 행 — 고치지 않고 현재 동작을 고정한다(결정 전)
    private static FillCase diverge(String name, OrderType type, OrderDirection direction, String limit,
                                    String open, String high, String low, String close,
                                    String backtestFill, String mockFill) {
        return new FillCase("[불일치] " + name, type, direction, dec(limit), dec(open), dec(high), dec(low), dec(close),
                dec(backtestFill), dec(mockFill));
    }

    private static BigDecimal dec(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    // 지정가는 모두 100.00 — 경계(같다)와 한 틱 위·아래를 본다. 인자 순서: 지정가, 시가, 고가, 저가, 종가, 기대 체결가
    public static final List<FillCase> CASES = List.of(
            // LOC 매수 — 종가 <= 지정가면 종가에 체결, 장중 저가는 보지 않는다
            same("LOC 매수 종가<지정가 체결", LOC, BUY, "100.00", "101.00", "102.00", "99.00", "99.99", "99.99"),
            same("LOC 매수 종가=지정가 체결", LOC, BUY, "100.00", "101.00", "102.00", "99.00", "100.00", "100.00"),
            same("LOC 매수 종가>지정가 미체결", LOC, BUY, "100.00", "101.00", "102.00", "99.00", "100.01", null),
            same("LOC 매수 저가만 지정가 아래 미체결", LOC, BUY, "100.00", "102.00", "103.00", "50.00", "101.00", null),
            // LOC 매도 — 종가 >= 지정가면 종가에 체결, 장중 고가는 보지 않는다
            same("LOC 매도 종가>지정가 체결", LOC, SELL, "100.00", "99.00", "101.00", "98.00", "100.01", "100.01"),
            same("LOC 매도 종가=지정가 체결", LOC, SELL, "100.00", "99.00", "101.00", "98.00", "100.00", "100.00"),
            same("LOC 매도 종가<지정가 미체결", LOC, SELL, "100.00", "99.00", "101.00", "98.00", "99.99", null),
            same("LOC 매도 고가만 지정가 위 미체결", LOC, SELL, "100.00", "98.00", "150.00", "97.00", "99.00", null),
            // MOC — 종가에 체결. 매도와 캡 없는 매수는 항상 체결
            same("MOC 매도 지정가와 무관하게 종가 체결", MOC, SELL, "999.00", "95.00", "96.00", "90.00", "91.00", "91.00"),
            same("MOC 매수 지정가 없음 종가 체결", MOC, BUY, null, "95.00", "110.00", "90.00", "108.00", "108.00"),
            same("MOC 매수 지정가 0 종가 체결", MOC, BUY, "0", "95.00", "110.00", "90.00", "108.00", "108.00"),
            same("MOC 매수 종가<캡 체결", MOC, BUY, "100.00", "95.00", "110.00", "90.00", "99.99", "99.99"),
            same("MOC 매수 종가=캡 체결", MOC, BUY, "100.00", "95.00", "110.00", "90.00", "100.00", "100.00"),
            diverge("MOC 매수 종가>캡 — 백테스트 미체결, 모의계좌 종가 체결", MOC, BUY, "100.00",
                    "95.00", "110.00", "90.00", "100.01", null, "100.01"),
            // MOO — 시가에 체결. 매수는 시가 <= 캡일 때만
            same("MOO 매도 지정가와 무관하게 시가 체결", MOO, SELL, "999.00", "95.00", "96.00", "90.00", "91.00", "95.00"),
            same("MOO 매수 지정가 없음 시가 체결", MOO, BUY, null, "95.00", "110.00", "90.00", "108.00", "95.00"),
            same("MOO 매수 시가<캡 체결", MOO, BUY, "100.00", "99.99", "110.00", "90.00", "108.00", "99.99"),
            same("MOO 매수 시가=캡 체결", MOO, BUY, "100.00", "100.00", "110.00", "90.00", "108.00", "100.00"),
            same("MOO 매수 시가>캡 미체결(저가가 캡 아래여도)", MOO, BUY, "100.00", "100.01", "110.00", "90.00", "95.00", null),
            diverge("MOO 매수 지정가 0 — 백테스트 시가 체결, 모의계좌 미체결", MOO, BUY, "0",
                    "95.00", "110.00", "90.00", "108.00", "95.00", null),
            // LIMIT 매수 — 저가 <= 지정가면 체결, 체결가 min(지정가, 시가)
            same("LIMIT 매수 저가<지정가 지정가 체결", LIMIT, BUY, "100.00", "105.00", "108.00", "99.99", "104.00", "100.00"),
            same("LIMIT 매수 저가=지정가 지정가 체결", LIMIT, BUY, "100.00", "105.00", "108.00", "100.00", "104.00", "100.00"),
            same("LIMIT 매수 저가>지정가 미체결", LIMIT, BUY, "100.00", "105.00", "108.00", "100.01", "104.00", null),
            same("LIMIT 매수 시가=지정가 지정가 체결", LIMIT, BUY, "100.00", "100.00", "108.00", "99.00", "104.00", "100.00"),
            same("LIMIT 매수 시가<지정가(갭하락) 시가 체결", LIMIT, BUY, "100.00", "95.00", "97.00", "94.00", "96.00", "95.00"),
            // LIMIT 매도 — 고가 >= 지정가면 체결, 체결가 max(지정가, 시가)
            same("LIMIT 매도 고가>지정가 지정가 체결", LIMIT, SELL, "100.00", "95.00", "100.01", "94.00", "96.00", "100.00"),
            same("LIMIT 매도 고가=지정가 지정가 체결", LIMIT, SELL, "100.00", "95.00", "100.00", "94.00", "96.00", "100.00"),
            same("LIMIT 매도 고가<지정가 미체결", LIMIT, SELL, "100.00", "95.00", "99.99", "94.00", "96.00", null),
            same("LIMIT 매도 시가=지정가 지정가 체결", LIMIT, SELL, "100.00", "100.00", "101.00", "94.00", "96.00", "100.00"),
            same("LIMIT 매도 시가>지정가(갭상승) 시가 체결", LIMIT, SELL, "100.00", "105.00", "106.00", "103.00", "104.00", "105.00")
    );

    public static Stream<FillCase> cases() {
        return CASES.stream();
    }
}
