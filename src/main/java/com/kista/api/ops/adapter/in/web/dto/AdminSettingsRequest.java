package com.kista.api.ops.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.shared.kernel.Broker;
import com.kista.api.ops.domain.model.BenchmarkFieldSettings;
import com.kista.api.ops.domain.model.BenchmarkSettings;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.web.ProblemDetailMappings.FieldRejection;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

// 관리자 전체 런타임 설정 갱신 요청
public record AdminSettingsRequest(
        @Schema(description = "가입 승인 정책 설정")
        @NotNull(message = "가입 승인 정책 설정은 필수입니다.") @Valid AuthRequest auth,
        @Schema(description = "증권사별 신규 등록/연결 테스트 활성화 설정 (key=Broker, 모든 증권사 필수)")
        @NotNull(message = "증권사별 설정은 필수입니다.") Map<Broker, @Valid BrokerRequest> brokers,
        @Schema(description = "전략별 신규 생성 정책 설정 (key=StrategyType, 모든 전략 필수)")
        @NotNull(message = "전략별 설정은 필수입니다.") Map<StrategyType, @Valid StrategyRequest> strategies,
        @Schema(description = "ETF 벤치마크 비교 자산 설정 (생략 시 기존 값 유지)")
        @Valid @Nullable BenchmarkRequest benchmarks
) {
    private static final BigDecimal MAX_BAND_WIDTH_EXCLUSIVE = BigDecimal.valueOf(100); // VR 밴드 폭(%) 상한 — 이 값부터 거절

    // 요청 전체를 도메인 설정으로 바꾼다 — 칸별 거절을 모두 모아 한 번에 400 fieldErrors(경로 포함)로 돌려준다.
    public RuntimeSettings toDomain() {
        List<FieldRejection> rejections = new ArrayList<>();
        Map<Broker, BrokerSettings> brokerSettings = new EnumMap<>(Broker.class);
        for (Broker broker : Broker.values()) {
            BrokerRequest value = brokers.get(broker);
            if (value == null) {
                rejections.add(new FieldRejection("brokers[" + broker + "]", "증권사 설정은 필수입니다."));
            } else {
                brokerSettings.put(broker, new BrokerSettings(value.enabled()));
            }
        }
        Map<StrategyType, StrategyCreationSettings> strategySettings = new EnumMap<>(StrategyType.class);
        for (StrategyType type : StrategyType.values()) {
            StrategyRequest value = strategies.get(type);
            String path = "strategies[" + type + "]";
            if (value == null) {
                rejections.add(new FieldRejection(path, "전략 설정은 필수입니다."));
                continue;
            }
            StrategyCreationSettings converted = value.toDomain(type, path, rejections);
            if (converted != null) strategySettings.put(type, converted);
        }
        if (!rejections.isEmpty()) throw new SettingsRejectedException(rejections);

        BenchmarkSettings benchmarkSettings = benchmarks != null ? benchmarks.toDomain() : null;
        return new RuntimeSettings(new RuntimeSettings.Auth(auth.approvalRequired()),
                brokerSettings, strategySettings, benchmarkSettings);
    }

    // 변환 1건 — 도메인 검증(IllegalArgumentException)은 그 칸의 거절로 모으고 null을 돌려준다
    private static <T> @Nullable T convert(List<FieldRejection> rejections, String path, Supplier<T> conversion) {
        try {
            return conversion.get();
        } catch (IllegalArgumentException e) {
            rejections.add(new FieldRejection(path, e.getMessage()));
            return null;
        }
    }

    // 필드 허용값이 모두 양수인지 검증 — divisionCount/bandWidth/intervalWeeks 3곳 공통
    private static void requirePositive(List<? extends Number> allowedValues) {
        if (allowedValues.stream().anyMatch(v -> v.doubleValue() <= 0)) {
            throw new IllegalArgumentException("허용값은 0보다 커야 합니다.");
        }
    }

    // 매수 기준선 = V × (1 − 밴드/100) — 100 이상이면 0원 이하 매수 주문이 만들어진다. 이미 저장된 값의 로드는 막지 않으려고 요청에서만 본다
    private static void requireBandWidthBelowLimit(FieldRequest<BigDecimal> value) {
        if (Stream.concat(value.allowedValues().stream(), Stream.of(value.defaultValue()))
                .anyMatch(v -> v.compareTo(MAX_BAND_WIDTH_EXCLUSIVE) >= 0)) {
            throw new IllegalArgumentException("VR 전략의 밴드 폭은 100보다 작아야 합니다.");
        }
    }

    public record AuthRequest(
            @Schema(description = "신규 가입 승인 필요 여부")
            @NotNull(message = "가입 승인 필요 여부는 필수입니다.") Boolean approvalRequired) { // 가입 승인 관리자 입력
    }

    public record BrokerRequest(
            @Schema(description = "증권사 신규 계좌 등록/연결 테스트 허용 여부")
            @NotNull(message = "증권사 활성화 여부는 필수입니다.") Boolean enabled) { // 증권사 활성화 관리자 입력
    }

    public record StrategyRequest(
            @Schema(description = "신규 전략 생성 허용 여부")
            @NotNull(message = "전략 생성 허용 여부는 필수입니다.") Boolean enabled,
            @Schema(description = "전략별 생성 필드 설정")
            @NotNull(message = "전략별 생성 필드 설정은 필수입니다.") @Valid FieldRequests fields
    ) { // 전략 생성 관리자 입력
        // 전략 1건 변환 — 칸별 거절은 rejections에 모으고, 하나라도 있으면 null
        @Nullable StrategyCreationSettings toDomain(StrategyType type, String path, List<FieldRejection> rejections) {
            int before = rejections.size();
            String fieldsPath = path + ".fields";
            var ticker = convert(rejections, fieldsPath + ".ticker", () -> {
                StrategyFieldSettings<StrategyTicker> value = fields.tickerValue();
                RuntimeSettings.requireTickersWithinCapability(type, value);
                return value;
            });
            var divisionCount = type == StrategyType.INFINITE
                    ? convert(rejections, fieldsPath + ".divisionCount", () -> fields.divisionCountValue()) : null;
            var recurringMode = type == StrategyType.VR
                    ? convert(rejections, fieldsPath + ".recurringMode", () -> fields.recurringModeValue()) : null;
            var bandWidth = type == StrategyType.VR
                    ? convert(rejections, fieldsPath + ".bandWidth", () -> fields.bandWidthValue()) : null;
            var intervalWeeks = type == StrategyType.VR
                    ? convert(rejections, fieldsPath + ".intervalWeeks", () -> fields.intervalWeeksValue()) : null;
            if (rejections.size() > before) return null;
            return convert(rejections, path, () -> new StrategyCreationSettings(enabled, ticker, divisionCount, recurringMode, bandWidth, intervalWeeks));
        }
    }

    public record FieldRequests(
            @Schema(description = "종목 생성 필드 설정")
            @Valid @Nullable FieldRequest<StrategyTicker> ticker,
            @Schema(description = "무한매수 분할 수 필드 설정 (INFINITE 전용)")
            @Valid @Nullable FieldRequest<Integer> divisionCount,
            @Schema(description = "VR 정기 입출금 방향 필드 설정 (VR 전용)")
            @Valid @Nullable FieldRequest<RecurringMode> recurringMode,
            @Schema(description = "VR 밴드 폭 필드 설정 (%, 0 초과 100 미만, VR 전용)")
            @Valid @Nullable FieldRequest<BigDecimal> bandWidth,
            @Schema(description = "VR 롤오버 주기 필드 설정 (주 단위, VR 전용)")
            @Valid @Nullable FieldRequest<Integer> intervalWeeks
    ) { // 전략별 관리자 생성 필드 입력
        StrategyFieldSettings<StrategyTicker> tickerValue() { return require(ticker).toDomain(); }

        StrategyFieldSettings<Integer> divisionCountValue() { return positive(require(divisionCount)); }

        StrategyFieldSettings<RecurringMode> recurringModeValue() { return require(recurringMode).toDomain(); }

        StrategyFieldSettings<BigDecimal> bandWidthValue() {
            FieldRequest<BigDecimal> value = require(bandWidth);
            requireBandWidthBelowLimit(value);
            return positive(value);
        }

        StrategyFieldSettings<Integer> intervalWeeksValue() { return positive(require(intervalWeeks)); }

        private static <T> FieldRequest<T> require(@Nullable FieldRequest<T> value) {
            if (value == null) throw new IllegalArgumentException("이 전략에 필요한 필드 설정입니다.");
            return value;
        }

        private static <T extends Number> StrategyFieldSettings<T> positive(FieldRequest<T> value) {
            requirePositive(value.allowedValues());
            return value.toDomain();
        }
    }

    public record FieldRequest<T>(
            @Schema(description = "사용자 입력 허용 여부")
            @NotNull(message = "사용자 입력 허용 여부는 필수입니다.") Boolean customizable,
            @Schema(description = "허용 값 목록")
            @NotNull(message = "허용 값 목록은 필수입니다.") List<@NotNull(message = "허용 값은 비워 둘 수 없습니다.") T> allowedValues,
            @Schema(description = "신규 생성 기본값")
            @NotNull(message = "기본값은 필수입니다.") T defaultValue
    ) { // 개별 생성 필드 관리자 입력
        StrategyFieldSettings<T> toDomain() {
            return new StrategyFieldSettings<>(customizable, allowedValues, defaultValue);
        }
    }

    public record BenchmarkRequest(
            @Schema(description = "ETF 벤치마크 비교 자산 설정")
            @NotNull(message = "ETF 벤치마크 설정은 필수입니다.") @Valid BenchmarkFieldRequest<EtfBenchmarkSymbol> etf
    ) { // 벤치마크 비교 자산 관리자 입력 — EtfBenchmarkSymbol enum 직결로 시세 동기화 대상 밖 심볼 저장을 막는다
        BenchmarkSettings toDomain() {
            return new BenchmarkSettings(new BenchmarkFieldSettings<>(
                    etf.allowedValues(), etf.defaultValue()));
        }
    }

    public record BenchmarkFieldRequest<T>(
            @Schema(description = "허용 값 목록")
            @NotNull(message = "허용 값 목록은 필수입니다.") List<@NotNull(message = "허용 값은 비워 둘 수 없습니다.") T> allowedValues,
            @Schema(description = "비교 기본값")
            @NotNull(message = "기본값은 필수입니다.") T defaultValue
    ) { // 개별 벤치마크 필드 관리자 입력
    }
}
