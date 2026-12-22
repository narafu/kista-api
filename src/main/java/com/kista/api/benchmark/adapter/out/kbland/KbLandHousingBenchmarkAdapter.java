package com.kista.api.benchmark.adapter.out.kbland;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.api.benchmark.domain.model.HousingBenchmarkPrice;
import com.kista.api.benchmark.domain.model.HousingPriceIndex;
import com.kista.api.benchmark.application.port.output.HousingBenchmarkFeedPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
class KbLandHousingBenchmarkAdapter implements HousingBenchmarkFeedPort {

    private static final String APT_QTE_SALE_PRICE_PATH = "/bfmstat/weekMnthlyHuseTrnd/avgPrcPerPorela"
            + "?title=%EC%95%84%ED%8C%8C%ED%8A%B8+5%EB%B6%84%EC%9C%84+%EB%A7%A4%EB%A7%A4%ED%8F%89%EA%B7%A0%EA%B0%80%EA%B2%A9"
            + "&%EB%A7%A4%EB%A7%A4%EC%A0%84%EC%84%B8%EC%BD%94%EB%93%9C=01"
            + "&%EB%A9%94%EB%89%B4%EC%BD%94%EB%93%9C=01"
            + "&%EA%B8%B0%EA%B0%84=1"; // 최근 1년치

    // years는 요청마다 동적으로 붙는다 (매주는 최근 구간만, 매월 풀 리프레시는 20년 전체)
    private static final String WEEKLY_APT_SALE_PRICE_INDEX_PATH = "/bfmstat/weekMnthlyHuseTrnd/priceIndex"
            + "?%EB%A7%A4%EB%AC%BC%EC%A2%85%EB%B3%84%EA%B5%AC%EB%B6%84=01"
            + "&%EB%A7%A4%EB%A7%A4%EC%A0%84%EC%84%B8%EC%BD%94%EB%93%9C=01"
            + "&%EC%9B%94%EA%B0%84%EC%A3%BC%EA%B0%84%EA%B5%AC%EB%B6%84%EC%BD%94%EB%93%9C=02"
            + "&%EA%B8%B0%EA%B0%84=";

    private static final String QUINTILE_LABEL = "KB Land 주택 벤치마크";
    private static final String INDEX_LABEL = "KB Land 주간 아파트 매매가격지수";

    private static final DateTimeFormatter BASE_MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyyMM");
    private static final DateTimeFormatter UPDATED_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");

    private static final ParameterizedTypeReference<Envelope<KbLandData>> PRICE_ENVELOPE =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<Envelope<KbLandIndexData>> INDEX_ENVELOPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient kbLandRestClient; // 빈 이름: kbLandRestClient — baseUrl은 KbLandConfig에서 설정
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public List<HousingBenchmarkPrice> fetchAptQteSalePrices() {
        KbLandData data = fetch(APT_QTE_SALE_PRICE_PATH, PRICE_ENVELOPE, QUINTILE_LABEL);
        LocalDate sourceUpdatedDate = parseUpdatedDate(data.updatedDate(), QUINTILE_LABEL);
        Instant fetchedAt = Instant.now(clock);
        // 지역 목록이 없으면 응답 구조가 바뀐 것 — 빈 목록으로 넘기면 0행 저장이 "완료"로 보인다
        requireField(data.regionList(), "데이터리스트", QUINTILE_LABEL);
        List<HousingBenchmarkPrice> prices = new ArrayList<>();
        SkipCounter skipped = new SkipCounter();

        // 지역별 dataList를 월별 도메인 행으로 평탄화한다. 결측·형식 오류 행은 주간 지수와 같이 그 행만 건너뛴다.
        for (KbLandRegion region : data.regionList()) {
            if (region.dataList() == null) {
                skipped.add(region.regionCode(), "전체(dataList 없음)");
                continue;
            }
            for (KbLandMonthlyPrice monthlyPrice : region.dataList()) {
                LocalDate baseMonth = parseBaseMonth(monthlyPrice.baseMonth());
                if (baseMonth == null || !hasCompleteQuintileData(monthlyPrice)) {
                    skipped.add(region.regionCode(), monthlyPrice.baseMonth());
                    continue;
                }
                prices.add(toDomain(region, monthlyPrice, baseMonth, sourceUpdatedDate, fetchedAt));
            }
        }

        skipped.logIfAny("KB Land 5분위 가격 결측·형식 오류 스킵");
        log.info("KB Land 주택 벤치마크 조회 완료: rows={}", prices.size());
        return prices;
    }

    @Override
    public List<HousingPriceIndex> fetchWeeklyAptSalePriceIndex(int years) {
        KbLandIndexData data = fetch(WEEKLY_APT_SALE_PRICE_INDEX_PATH + years, INDEX_ENVELOPE, INDEX_LABEL);
        List<String> baseDates = requireField(data.baseDates(), "날짜리스트", INDEX_LABEL);
        requireField(data.regionList(), "데이터리스트", INDEX_LABEL);
        LocalDate sourceUpdatedDate = parseUpdatedDate(data.updatedDate(), INDEX_LABEL);
        Instant fetchedAt = Instant.now(clock);
        List<HousingPriceIndex> indices = new ArrayList<>();
        SkipCounter skipped = new SkipCounter();

        // 지역마다 반복 파싱하지 않도록 baseDates를 1회만 LocalDate로 변환한다(형식 오류 시 해당 인덱스는 null로 남겨 skip).
        List<LocalDate> parsedBaseDates = parseBaseDates(baseDates);

        // 지역별 dataList를 주별 도메인 행으로 평탄화한다. dataList는 날짜마다 지수 하나 + 맨 뒤 전주대비 변동률 하나다.
        // 길이가 다르면 날짜와 값의 짝이 어긋난 것이라(변동률이 지수로, 또는 전 구간이 한 칸 밀려 저장된다) 그 수집을 실패시킨다.
        for (KbLandIndexRegion region : data.regionList()) {
            if (region.dataList() == null) {
                skipped.add(region.regionCode(), "전체(dataList 없음)");
                continue;
            }
            if (region.dataList().size() != baseDates.size() + 1) {
                throw new IllegalStateException(INDEX_LABEL + " 응답 형식 오류: region=" + region.regionCode()
                        + " 값 " + region.dataList().size() + "개, 날짜 " + baseDates.size() + "개(값은 날짜+1개여야 함)");
            }
            // 조사가 늦게 시작된 지역(세종 2013년·광주 2026년)은 첫 값 이전이 모두 null이다 — 결측으로 세면 매주 천 행 넘게 경고돼 진짜 결측이 묻힌다
            boolean started = false;
            for (int i = 0; i < baseDates.size(); i++) {
                BigDecimal indexValue = region.dataList().get(i);
                if (indexValue == null && !started) continue;
                started = true;
                LocalDate baseDate = parsedBaseDates.get(i);
                if (indexValue == null || baseDate == null) {
                    skipped.add(region.regionCode(), baseDates.get(i));
                    continue;
                }
                indices.add(new HousingPriceIndex(
                        HousingPriceIndex.SOURCE_KBLAND,
                        HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX,
                        region.regionCode(),
                        region.regionName(),
                        baseDate,
                        indexValue,
                        sourceUpdatedDate,
                        fetchedAt
                ));
            }
            // 값이 하나도 없는 지역은 시작 전이 아니라 결측이다
            if (!started) skipped.add(region.regionCode(), "전체(값 없음)");
        }

        skipped.logIfAny("KB Land 주간 아파트 매매가격지수 결측 스킵");
        log.info("KB Land 주간 아파트 매매가격지수 조회 완료: rows={}", indices.size());
        return indices;
    }

    // 공용 GET + resultCode/body 검증 — 두 API 모두 { dataHeader: {resultCode}, dataBody: { data } } 봉투 구조를 공유한다.
    private <T> T fetch(String path, ParameterizedTypeReference<Envelope<T>> type, String apiLabel) {
        Envelope<T> response = kbLandRestClient.get().uri(path).retrieve().body(type);
        if (response == null) {
            throw new IllegalStateException(apiLabel + " API 응답이 비어있음");
        }
        validateResultCode(response.dataHeader(), apiLabel);
        T data = response.dataBody() == null ? null : response.dataBody().data();
        if (data == null) {
            throw new IllegalStateException(apiLabel + " API 응답이 비어있음");
        }
        return data;
    }

    private static HousingBenchmarkPrice toDomain(
            KbLandRegion region,
            KbLandMonthlyPrice monthlyPrice,
            LocalDate baseMonth,
            LocalDate sourceUpdatedDate,
            Instant fetchedAt) {
        return new HousingBenchmarkPrice(
                HousingBenchmarkPrice.SOURCE_KBLAND,
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE,
                region.regionCode(),
                region.regionName(),
                baseMonth,
                monthlyPrice.firstQuintilePrice(),
                monthlyPrice.secondQuintilePrice(),
                monthlyPrice.thirdQuintilePrice(),
                monthlyPrice.fourthQuintilePrice(),
                monthlyPrice.fifthQuintilePrice(),
                monthlyPrice.fifthQuintileRatio(),
                sourceUpdatedDate,
                fetchedAt
        );
    }

    // 형식 오류·null은 null — 호출부가 그 행만 건너뛴다
    private static @Nullable LocalDate parseBaseMonth(String value) {
        if (value == null) return null;
        try {
            return YearMonth.parse(value, BASE_MONTH_FORMATTER).atDay(1);
        } catch (DateTimeParseException _) {
            return null;
        }
    }

    // 업데이트일자는 표시용 메타데이터지만 형식이 바뀌면 응답 구조가 바뀐 신호라 실패시킨다 — 알림에서 어느 값인지 보이게 감싼다
    private static @Nullable LocalDate parseUpdatedDate(String value, String apiLabel) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value, UPDATED_DATE_FORMATTER);
        } catch (DateTimeParseException e) {
            throw new IllegalStateException(apiLabel + " 응답 형식 오류: 업데이트일자=" + value, e);
        }
    }

    // 응답의 필수 목록이 없으면 구조가 바뀐 것 — 빈 목록으로 바꾸지 않고 실패시킨다
    private static <T> T requireField(@Nullable T value, String field, String apiLabel) {
        if (value == null) {
            throw new IllegalStateException(apiLabel + " 응답 형식 오류: " + field + " 없음");
        }
        return value;
    }

    // 건너뛴 행(값이 통째로 없는 지역은 1건)을 행마다 warn하면 필드가 통째로 빠졌을 때 수만 줄이 된다 — 개수와 첫 예시만 한 줄로 남긴다
    private static final class SkipCounter {
        private int count;
        private @Nullable String first;

        void add(String regionCode, String baseDate) {
            if (count++ == 0) first = "region=" + regionCode + ", baseDate=" + baseDate;
        }

        void logIfAny(String message) {
            if (count > 0) log.warn("{}: {}건 (첫 건 {})", message, count, first);
        }
    }

    // 날짜리스트를 1회만 파싱 — 형식 오류나 null은 해당 인덱스만 null로 남겨 skip 대상으로 취급한다.
    private static List<LocalDate> parseBaseDates(List<String> baseDates) {
        List<LocalDate> parsed = new ArrayList<>(baseDates.size());
        for (String baseDate : baseDates) {
            try {
                parsed.add(baseDate == null ? null : LocalDate.parse(baseDate, UPDATED_DATE_FORMATTER));
            } catch (DateTimeParseException _) {
                parsed.add(null); // 해당 날짜 행은 결측 스킵 요약에 함께 센다
            }
        }
        return parsed;
    }

    // 월별 데이터가 모든 필수 5분위 필드를 포함하는지 확인한다.
    private static boolean hasCompleteQuintileData(KbLandMonthlyPrice monthlyPrice) {
        return monthlyPrice.firstQuintilePrice() != null
                && monthlyPrice.secondQuintilePrice() != null
                && monthlyPrice.thirdQuintilePrice() != null
                && monthlyPrice.fourthQuintilePrice() != null
                && monthlyPrice.fifthQuintilePrice() != null
                && monthlyPrice.fifthQuintileRatio() != null;
    }

    // resultCode 검증 — 실패 시 body가 비어있는 게 정상이라 body 검증보다 우선 수행한다.
    private void validateResultCode(KbLandHeader header, String apiLabel) {
        if (header == null || !"10000".equals(header.resultCode())) {
            throw new IllegalStateException(apiLabel + " API 오류: resultCode="
                    + (header == null ? null : header.resultCode()));
        }
    }

    // KB Land 공용 응답 봉투 — 5분위/주간지수 두 API가 { dataHeader: {resultCode}, dataBody: { data: T } } 구조를 공유한다.
    record KbLandHeader(String resultCode) {}

    record Envelope<T>(KbLandHeader dataHeader, EnvelopeBody<T> dataBody) {}

    record EnvelopeBody<T>(T data) {}

    record KbLandData(
            @JsonProperty("업데이트일자") String updatedDate,
            @JsonProperty("데이터리스트") List<KbLandRegion> regionList
    ) {}

    record KbLandRegion(
            @JsonProperty("지역코드") String regionCode,
            @JsonProperty("지역명") String regionName,
            List<KbLandMonthlyPrice> dataList
    ) {}

    record KbLandMonthlyPrice(
            @JsonProperty("기준날짜") String baseMonth,
            @JsonProperty("1분위") BigDecimal firstQuintilePrice,
            @JsonProperty("2분위") BigDecimal secondQuintilePrice,
            @JsonProperty("3분위") BigDecimal thirdQuintilePrice,
            @JsonProperty("4분위") BigDecimal fourthQuintilePrice,
            @JsonProperty("5분위") BigDecimal fifthQuintilePrice,
            @JsonProperty("5분위배율") BigDecimal fifthQuintileRatio
    ) {}

    // KB Land 주간 아파트 매매가격지수 응답 data — 5분위 응답과 구조가 달라 별도 record로 분리
    record KbLandIndexData(
            @JsonProperty("업데이트일자") String updatedDate,
            @JsonProperty("날짜리스트") List<String> baseDates,
            @JsonProperty("데이터리스트") List<KbLandIndexRegion> regionList
    ) {}

    record KbLandIndexRegion(
            @JsonProperty("지역코드") String regionCode,
            @JsonProperty("지역명") String regionName,
            List<BigDecimal> dataList
    ) {}
}
