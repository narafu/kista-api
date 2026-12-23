package com.kista.api.ops.domain.model;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;

// 런타임 설정 한 벌 — 이 record가 그대로 도메인 값이자 관리자 설정 응답이고 admin_runtime_settings의 jsonb다.
// 증권사 허용·전략 생성 정책의 집행은 trading-core가 BrokerEnabledPort·StrategyCreationPolicyPort로 읽어서 한다.
// PUT 요청만 AdminSettingsRequest로 따로 받는다(칸별 거절을 모두 모으려면 잘못된 값도 담을 수 있어야 한다)
@NullMarked
@Schema(name = "RuntimeSettingsResponse") // 스키마 이름은 kista-ui 생성 타입 계약
public record RuntimeSettings(
        @Schema(description = "가입·인증 공개 설정")
        Auth auth,
        @Schema(description = "증권사별 공개 설정")
        Map<Broker, BrokerSettings> brokers, // 모든 Broker 키 필수
        @Schema(description = "전략 타입별 생성 정책 설정")
        Map<StrategyType, StrategyCreationSettings> strategies, // 모든 StrategyType 키 필수
        @Schema(description = "ETF 벤치마크 비교 자산 설정")
        BenchmarkSettings benchmarks
) {
    @Schema(name = "AuthResponse")
    public record Auth(
            @Schema(description = "가입 승인 필수 여부")
            boolean approvalRequired) { // 가입 승인 정책
    }

    public RuntimeSettings {
        Objects.requireNonNull(auth, "auth settings");
        brokers = immutableEnumMap(Broker.class, brokers, "broker");
        strategies = immutableEnumMap(StrategyType.class, strategies, "strategy");
        strategies.forEach((type, settings) -> requireTickersWithinCapability(type, settings.ticker()));
        // benchmarks가 없는 저장 행과 생략한 요청은 기본값으로 보충한다
        if (benchmarks == null) benchmarks = BenchmarkSettings.defaults();
    }

    // 현재 운영 동작을 보존하는 기본값 — 저장 행이 없을 때와 신규 enum 상수 백필에 쓰인다
    public static RuntimeSettings defaults() {
        Map<Broker, BrokerSettings> brokers = new EnumMap<>(Broker.class);
        for (Broker broker : Broker.values()) {
            brokers.put(broker, new BrokerSettings(true));
        }
        brokers.put(Broker.MERITZ, new BrokerSettings(false)); // 모의계좌 없음 — 운영자가 본인 계좌 검증 후 켠다
        Map<StrategyType, StrategyCreationSettings> strategies = new EnumMap<>(StrategyType.class);
        strategies.put(StrategyType.INFINITE, new StrategyCreationSettings(true,
                field(true, List.copyOf(StrategyType.INFINITE.capability().availableTickers()), StrategyTicker.SOXL),
                field(true, List.of(20, 30, 40), StrategyDefaults.DEFAULT_DIVISION_COUNT), null, null, null));
        strategies.put(StrategyType.PRIVACY, new StrategyCreationSettings(true,
                field(false, List.of(StrategyTicker.SOXL), StrategyTicker.SOXL), null, null, null, null));
        strategies.put(StrategyType.VR, new StrategyCreationSettings(true,
                field(false, List.of(StrategyTicker.TQQQ), StrategyTicker.TQQQ), null,
                field(true, List.of(RecurringMode.values()), RecurringMode.HOLD),
                field(true, List.of(BigDecimal.valueOf(10), BigDecimal.valueOf(15), BigDecimal.valueOf(20)), BigDecimal.valueOf(15)),
                field(true, List.of(1, 2, 4), 2)));
        strategies.put(StrategyType.DCA, new StrategyCreationSettings(false, // 단계 배포 — 운영자가 관리자 설정에서 켠다
                field(true, List.copyOf(StrategyType.DCA.capability().availableTickers()),
                        StrategyTicker.UPRO), null, null, null, null));
        return new RuntimeSettings(new Auth(true), brokers, strategies, BenchmarkSettings.defaults());
    }

    // 신규 가입 승인 필요 여부
    public boolean approvalRequired() {
        return auth.approvalRequired();
    }

    // 증권사 하나의 신규 등록 허용 여부
    public boolean brokerEnabled(Broker broker) {
        return brokers.get(broker).enabled();
    }

    // 전략 타입 하나의 생성 정책
    public StrategyCreationSettings strategy(StrategyType type) {
        return strategies.get(type);
    }

    // benchmarks만 교체 — 요청에서 benchmarks가 생략됐을 때 기존 값을 유지하는 데 쓴다
    public RuntimeSettings withBenchmarks(BenchmarkSettings newBenchmarks) {
        return new RuntimeSettings(auth, brokers, strategies, newBenchmarks);
    }

    private static <T> StrategyFieldSettings<T> field(boolean customizable, List<T> values, T defaultValue) {
        return new StrategyFieldSettings<>(customizable, values, defaultValue);
    }

    // 각 타입 ticker 허용값은 capability 티커의 부분집합 — 관리자가 INFINITE에 DCA 전용 티커를 여는 설정을 저장 시점에 거부
    // 관리자 요청 변환도 같은 검사를 전략별로 불러 거절을 그 전략의 ticker 칸에 붙인다
    public static void requireTickersWithinCapability(StrategyType type, StrategyFieldSettings<StrategyTicker> ticker) {
        if (!type.capability().availableTickers().containsAll(ticker.allowedValues())) {
            throw new IllegalArgumentException(type + " 전략의 ticker 허용값은 전략 유형이 지원하는 종목 안에 있어야 합니다.");
        }
    }

    // 알 수 없는 문자열 키는 JSON 역직렬화에서 거부되고, 누락된 enum 키·null 값은 여기서 거부한다
    private static <K extends Enum<K>, V> Map<K, V> immutableEnumMap(Class<K> keyType, Map<K, V> values, String label) {
        Objects.requireNonNull(values, label + " settings");
        EnumMap<K, V> copy = new EnumMap<>(keyType);
        copy.putAll(values);
        if (copy.size() != keyType.getEnumConstants().length || copy.values().stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException(label + " 설정은 모든 키를 포함해야 합니다.");
        }
        return Map.copyOf(copy);
    }
}
