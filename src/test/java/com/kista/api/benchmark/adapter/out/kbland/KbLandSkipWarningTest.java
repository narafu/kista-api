package com.kista.api.benchmark.adapter.out.kbland;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

// KB Land 수집이 건너뛴 행을 몇 건으로 경고하는지 — 병렬로 뜨는 Spring 컨텍스트가 logback을 초기화해 캡처를 떼어내므로 단독 실행한다
@Isolated
class KbLandSkipWarningTest {

    private static KbLandHousingBenchmarkAdapter adapterResponding(String data) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(startsWith("/bfmstat/"))).andRespond(withSuccess(
                "{\"dataHeader\": {\"resultCode\": \"10000\"}, \"dataBody\": {\"data\": " + data + "}}",
                MediaType.APPLICATION_JSON));
        return new KbLandHousingBenchmarkAdapter(builder.build(), FixedClockTestConfig.FIXED);
    }

    @Test
    void fetchWeeklyAptSalePriceIndex_첫_값_이전의_null은_결측으로_세지_않고_중간_뒤쪽만_센다() {
        KbLandHousingBenchmarkAdapter adapter = adapterResponding("""
                {"업데이트일자": "20260803", "날짜리스트": ["20260629", "20260706", "20260713", "20260720", "20260727"],
                 "데이터리스트": [{"지역코드": "2900000000", "지역명": "광주", "dataList": [null, null, 100.0, null, 101.0, 0.1]},
                              {"지역코드": "1100000000", "지역명": "서울", "dataList": [100.0, 101.0, 102.0, 103.0, null, 0.5]}]}
                """);

        List<String> warnings = captureWarnings(() ->
                assertThat(adapter.fetchWeeklyAptSalePriceIndex(5)).hasSize(6));

        assertThat(warnings).containsExactly(
                "KB Land 주간 아파트 매매가격지수 결측 스킵: 2건 (첫 건 region=2900000000, baseDate=20260720)");
    }

    @Test
    void fetchWeeklyAptSalePriceIndex_첫_값_이전의_null만_있으면_경고하지_않는다() {
        KbLandHousingBenchmarkAdapter adapter = adapterResponding("""
                {"업데이트일자": "20260803", "날짜리스트": ["20260706", "20260713"],
                 "데이터리스트": [{"지역코드": "2900000000", "지역명": "광주", "dataList": [null, 100.0, 0.1]}]}
                """);

        assertThat(captureWarnings(() -> adapter.fetchWeeklyAptSalePriceIndex(5))).isEmpty();
    }

    @Test
    void fetchWeeklyAptSalePriceIndex_값이_없는_지역은_지역마다_한_건으로_센다() {
        KbLandHousingBenchmarkAdapter adapter = adapterResponding("""
                {"업데이트일자": "20260803", "날짜리스트": ["20260706", "20260713"],
                 "데이터리스트": [{"지역코드": "2600000000", "지역명": "부산"},
                              {"지역코드": "2700000000", "지역명": "대구", "dataList": [null, null, null]},
                              {"지역코드": "1100000000", "지역명": "서울", "dataList": [100.0, 101.0, 0.5]}]}
                """);

        List<String> warnings = captureWarnings(() ->
                assertThat(adapter.fetchWeeklyAptSalePriceIndex(5)).hasSize(2));

        assertThat(warnings).containsExactly(
                "KB Land 주간 아파트 매매가격지수 결측 스킵: 2건 (첫 건 region=2600000000, baseDate=전체(dataList 없음))");
    }

    @Test
    void fetchAptQteSalePrices_dataList가_없는_지역도_건너뜀으로_센다() {
        KbLandHousingBenchmarkAdapter adapter = adapterResponding("""
                {"업데이트일자": "20260715", "데이터리스트": [{"지역코드": "2600000000", "지역명": "부산"}]}
                """);

        assertThat(captureWarnings(() -> assertThat(adapter.fetchAptQteSalePrices()).isEmpty())).containsExactly(
                "KB Land 5분위 가격 결측·형식 오류 스킵: 1건 (첫 건 region=2600000000, baseDate=전체(dataList 없음))");
    }

    private static List<String> captureWarnings(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(KbLandHousingBenchmarkAdapter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }
}
