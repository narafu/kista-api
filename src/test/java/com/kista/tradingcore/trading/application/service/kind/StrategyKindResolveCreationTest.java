package com.kista.tradingcore.trading.application.service.kind;

import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import com.kista.tradingcore.trading.application.service.kind.infinite.InfiniteKind;
import com.kista.tradingcore.trading.application.service.kind.privacy.PrivacyKind;
import com.kista.tradingcore.trading.application.service.kind.vr.VrKind;
import com.kista.tradingcore.trading.domain.creation.ResolvedCreation;
import com.kista.tradingcore.trading.domain.creation.StrategyCreationRequest;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static com.kista.tradingcore.support.TradingFixtures.creationSettings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 등록 시 런타임 생성 정책 해석 규칙 — 생략은 기본값, 명시는 허용값·고정값 검사, 거절은 해당 필드에 귀속
@ExtendWith(MockitoExtension.class)
@DisplayName("StrategyKind.resolveCreation 단위 테스트")
class StrategyKindResolveCreationTest {

    // 해석은 협력자를 쓰지 않는다 — 생성자 인자는 Mockito가 null로 채운다
    @InjectMocks InfiniteKind infinite;
    @InjectMocks PrivacyKind privacy;
    @InjectMocks VrKind vr;
    @InjectMocks DcaKind dca;

    private StrategyKind kind(StrategyType type) {
        return switch (type) {
            case INFINITE -> infinite;
            case PRIVACY -> privacy;
            case VR -> vr;
            case DCA -> dca;
        };
    }

    private ResolvedCreation resolve(StrategyType type, StrategyCreationRequest request, StrategyCreationSettings settings) {
        return kind(type).resolveCreation(request, settings);
    }

    private void assertRejected(StrategyType type, StrategyCreationRequest request, StrategyCreationSettings settings,
                                String field, String message) {
        assertThatThrownBy(() -> resolve(type, request, settings))
                .isInstanceOfSatisfying(FieldRejectedException.class, e -> assertThat(e.field()).isEqualTo(field))
                .hasMessage(message);
    }

    private static StrategyCreationRequest tickerOnly(StrategyTicker ticker) {
        return new StrategyCreationRequest(ticker, null, null, null, null);
    }

    private static StrategyCreationRequest vrRequest(Integer intervalWeeks, BigDecimal bandWidth, Integer recurringAmount) {
        return new StrategyCreationRequest(null, null, intervalWeeks, bandWidth, recurringAmount);
    }

    private static StrategyCreationSettings vrSettings(StrategyFieldSettings<RecurringMode> recurringMode) {
        StrategyCreationSettings base = creationSettings(StrategyType.VR);
        return new StrategyCreationSettings(true, base.ticker(), null, recurringMode, base.bandWidth(), base.intervalWeeks());
    }

    // --- 종목 (전 종류 공통) ---

    @ParameterizedTest(name = "{0} {1} → {2}")
    @DisplayName("종목 생략은 정책 기본값, 허용 종목은 그대로")
    @CsvSource(nullValues = "-", value = {
            "INFINITE, -,    SOXL", "INFINITE, TQQQ, TQQQ",
            "PRIVACY,  -,    SOXL", "PRIVACY,  SOXL, SOXL",
            "VR,       -,    TQQQ", "VR,       TQQQ, TQQQ",
            "DCA,      -,    UPRO", "DCA,      QLD,  QLD"
    })
    void ticker_resolved(StrategyType type, StrategyTicker requested, StrategyTicker expected) {
        assertThat(resolve(type, tickerOnly(requested), creationSettings(type)).ticker()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("고정 종목과 다른 입력, 허용 목록 밖 종목은 ticker에 귀속해 거절한다")
    @CsvSource({
            "PRIVACY, TQQQ, 변경할 수 없는 필드는 기본값만 허용합니다.",
            "VR,      SOXL, 변경할 수 없는 필드는 기본값만 허용합니다.",
            "DCA,     SOXL, 허용되지 않는 값(SOXL)입니다."
    })
    void ticker_rejected(StrategyType type, StrategyTicker requested, String message) {
        assertRejected(type, tickerOnly(requested), creationSettings(type), "ticker", message);
    }

    // --- 분할 수 (INFINITE) ---

    @ParameterizedTest(name = "{0} → {1}")
    @DisplayName("INFINITE 분할 수 생략은 정책 기본값, 허용값은 그대로")
    @CsvSource(nullValues = "-", value = {"-, 20", "20, 20", "30, 30", "40, 40"})
    void divisionCount_resolved(Integer requested, int expected) {
        ResolvedCreation resolved = resolve(StrategyType.INFINITE,
                new StrategyCreationRequest(null, requested, null, null, null), creationSettings(StrategyType.INFINITE));

        assertThat(resolved).isEqualTo(new ResolvedCreation(StrategyTicker.SOXL, expected, null, null, null));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("INFINITE 분할 수는 0을 포함해 허용 목록 밖이면 거절한다")
    @CsvSource({"0", "25"})
    void divisionCount_outsideAllowed_rejected(int requested) {
        assertRejected(StrategyType.INFINITE, new StrategyCreationRequest(null, requested, null, null, null),
                creationSettings(StrategyType.INFINITE), "divisionCount", "허용되지 않는 값(" + requested + ")입니다.");
    }

    @Test
    @DisplayName("INFINITE 고정 분할 수는 생략·명시적 기본값만 받는다")
    void divisionCount_fixed() {
        StrategyCreationSettings fixed = new StrategyCreationSettings(true, creationSettings(StrategyType.INFINITE).ticker(),
                new StrategyFieldSettings<>(false, List.of(30), 30), null, null, null);

        assertThat(resolve(StrategyType.INFINITE, new StrategyCreationRequest(null, null, null, null, null), fixed).divisionCount()).isEqualTo(30);
        assertThat(resolve(StrategyType.INFINITE, new StrategyCreationRequest(null, 30, null, null, null), fixed).divisionCount()).isEqualTo(30);
        assertRejected(StrategyType.INFINITE, new StrategyCreationRequest(null, 40, null, null, null), fixed,
                "divisionCount", "변경할 수 없는 필드는 기본값만 허용합니다.");
    }

    @ParameterizedTest
    @DisplayName("PRIVACY·DCA는 요청 분할 수와 VR 필드를 무시하고 고정 분할 수만 싣는다")
    @CsvSource({"PRIVACY, SOXL", "DCA, UPRO"})
    void typesWithoutOwnFields_ignoreRequestFields(StrategyType type, StrategyTicker ticker) {
        ResolvedCreation resolved = resolve(type, new StrategyCreationRequest(null, 40, 2, BigDecimal.TEN, 100), creationSettings(type));

        assertThat(resolved).isEqualTo(new ResolvedCreation(ticker, StrategyDefaults.DEFAULT_DIVISION_COUNT, null, null, null));
    }

    // --- 주기·밴드 (VR) ---

    @Test
    @DisplayName("VR 생략 필드는 주기 2주·밴드 15·거치(0)로 채운다")
    void vr_omittedFields_useDefaults() {
        assertThat(resolve(StrategyType.VR, vrRequest(null, null, null), creationSettings(StrategyType.VR)))
                .isEqualTo(new ResolvedCreation(StrategyTicker.TQQQ, StrategyDefaults.DEFAULT_DIVISION_COUNT, 2, BigDecimal.valueOf(15), 0));
    }

    @ParameterizedTest(name = "주기 {0}, 밴드 {1} → {2}")
    @DisplayName("VR 주기·밴드는 허용 목록 밖이면 각 필드에 귀속해 거절한다")
    @CsvSource({
            "2, 12, bandWidth,     허용되지 않는 값(12)입니다.",
            "3, 15, intervalWeeks, 허용되지 않는 값(3)입니다."
    })
    void vr_bandAndInterval_outsideAllowed_rejected(int intervalWeeks, BigDecimal bandWidth, String field, String message) {
        assertRejected(StrategyType.VR, vrRequest(intervalWeeks, bandWidth, 0), creationSettings(StrategyType.VR), field, message);
    }

    @ParameterizedTest(name = "주기 {0}, 밴드 {1} → {2}")
    @DisplayName("VR 고정 주기·밴드는 명시적 기본값만 받는다 — 밴드는 자릿수가 달라도 같은 값이다")
    @CsvSource(nullValues = "-", value = {"2, 15, -", "2, 15.00, -", "2, 10, bandWidth", "4, 15, intervalWeeks"})
    void vr_fixedBandAndInterval(int intervalWeeks, BigDecimal bandWidth, String rejectedField) {
        StrategyCreationSettings base = creationSettings(StrategyType.VR);
        StrategyCreationSettings fixed = new StrategyCreationSettings(true, base.ticker(), null, base.recurringMode(),
                new StrategyFieldSettings<>(false, List.of(new BigDecimal("15")), new BigDecimal("15")),
                new StrategyFieldSettings<>(false, List.of(2), 2));

        if (rejectedField != null) {
            assertRejected(StrategyType.VR, vrRequest(intervalWeeks, bandWidth, 0), fixed, rejectedField, "변경할 수 없는 필드는 기본값만 허용합니다.");
            return;
        }
        ResolvedCreation resolved = resolve(StrategyType.VR, vrRequest(intervalWeeks, bandWidth, 0), fixed);
        assertThat(resolved.intervalWeeks()).isEqualTo(intervalWeeks);
        assertThat(resolved.bandWidth()).isEqualTo(bandWidth);
    }

    // --- 정기 입출금 (VR) ---

    // 정책 이름: DEPOSIT_ONLY=적립만 허용, DEPOSIT_DEFAULT=전부 허용·기본 적립, FIXED_HOLD=거치 고정
    enum RecurringPolicy {
        DEPOSIT_ONLY(new StrategyFieldSettings<>(true, List.of(RecurringMode.DEPOSIT), RecurringMode.DEPOSIT)),
        DEPOSIT_DEFAULT(new StrategyFieldSettings<>(true, List.of(RecurringMode.values()), RecurringMode.DEPOSIT)),
        FIXED_HOLD(new StrategyFieldSettings<>(false, List.of(RecurringMode.HOLD), RecurringMode.HOLD));

        private final StrategyFieldSettings<RecurringMode> settings;

        RecurringPolicy(StrategyFieldSettings<RecurringMode> settings) {
            this.settings = settings;
        }
    }

    @ParameterizedTest(name = "{0}, 금액 {1} → {2}")
    @DisplayName("VR 정기 입출금은 방향(부호)만 정책으로 보고 크기는 제한하지 않는다")
    @CsvSource(nullValues = "-", value = {
            "DEPOSIT_ONLY,    999,  999",
            "DEPOSIT_DEFAULT, -999, -999",
            "FIXED_HOLD,      -,    0",
            "FIXED_HOLD,      0,    0"
    })
    void vr_recurringAmount_resolved(RecurringPolicy policy, Integer requested, int expected) {
        assertThat(resolve(StrategyType.VR, vrRequest(2, BigDecimal.valueOf(15), requested), vrSettings(policy.settings)).recurringAmount())
                .isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}, 금액 {1}")
    @DisplayName("VR 정기 입출금은 허용하지 않는 방향, 크기를 알 수 없는 생략, 고정 정책의 0 아닌 금액을 거절한다")
    @CsvSource(nullValues = "-", value = {
            "DEPOSIT_ONLY,    -999, 허용되지 않는 값(WITHDRAW)입니다.",
            "DEPOSIT_DEFAULT, -,    정기 입출금액을 입력해야 합니다.",
            "FIXED_HOLD,      1,    고정 입출금 방식에서는 정기 입출금액을 0으로만 지정할 수 있습니다."
    })
    void vr_recurringAmount_rejected(RecurringPolicy policy, Integer requested, String message) {
        assertRejected(StrategyType.VR, vrRequest(2, BigDecimal.valueOf(15), requested), vrSettings(policy.settings), "recurringAmount", message);
    }
}
