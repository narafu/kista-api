package com.kista.api.benchmark.application.service;

import com.kista.api.benchmark.domain.model.HousingBenchmarkPrice;
import com.kista.api.benchmark.domain.model.HousingPriceIndex;
import com.kista.api.benchmark.application.port.output.HousingBenchmarkFeedPort;
import com.kista.api.benchmark.application.port.output.HousingBenchmarkPricePort;
import com.kista.api.benchmark.application.port.output.HousingPriceIndexPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

// KB Land 아파트 5분위 매매평균가격(월간)·주간 매매가격지수 수집·저장 — fetch -> upsert -> log.
// 실패는 잡지 않고 던진다: 호출하는 스케줄러의 SchedulerJobRunner가 FAILED 이벤트로 관리자에게 알린다.
@Slf4j
@Service
@RequiredArgsConstructor
public class HousingBenchmarkService {

    private final HousingBenchmarkFeedPort feedPort;
    private final HousingBenchmarkPricePort pricePort;
    private final HousingPriceIndexPort indexPort;

    // 최근 1년치 지역별 아파트 5분위 매매평균가격을 받아 upsert한다
    public void fetchQuintilePrices() {
        List<HousingBenchmarkPrice> prices = feedPort.fetchAptQteSalePrices();
        pricePort.upsertAll(prices);
        log.info("KB Land 주택 벤치마크 저장 완료: rows={}", prices.size());
    }

    // 지정 기간(년)의 지역별 주간 아파트 매매가격지수를 받아 upsert한다
    public void fetchWeeklyIndex(int years) {
        List<HousingPriceIndex> indices = feedPort.fetchWeeklyAptSalePriceIndex(years);
        indexPort.upsertAll(indices);
        log.info("KB Land 주간 아파트 매매가격지수 저장 완료: years={}, rows={}", years, indices.size());
    }
}
