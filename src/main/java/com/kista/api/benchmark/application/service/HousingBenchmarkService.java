package com.kista.api.benchmark.application.service;

import com.kista.api.benchmark.adapter.out.kbland.KbLandHousingBenchmarkAdapter;
import com.kista.api.benchmark.adapter.out.persistence.housingbenchmark.HousingBenchmarkPriceStore;
import com.kista.api.benchmark.adapter.out.persistence.housingbenchmark.HousingPriceIndexStore;
import com.kista.api.benchmark.domain.model.HousingBenchmarkPrice;
import com.kista.api.benchmark.domain.model.HousingPriceIndex;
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

    private final KbLandHousingBenchmarkAdapter feedAdapter;
    private final HousingBenchmarkPriceStore priceStore;
    private final HousingPriceIndexStore indexStore;

    // 최근 1년치 지역별 아파트 5분위 매매평균가격을 받아 upsert한다
    public void fetchQuintilePrices() {
        List<HousingBenchmarkPrice> prices = requireRows(feedAdapter.fetchAptQteSalePrices(), "KB Land 주택 벤치마크");
        priceStore.upsertAll(prices);
        log.info("KB Land 주택 벤치마크 저장 완료: rows={}", prices.size());
    }

    // 지정 기간(년)의 지역별 주간 아파트 매매가격지수를 받아 upsert한다
    public void fetchWeeklyIndex(int years) {
        List<HousingPriceIndex> indices = requireRows(feedAdapter.fetchWeeklyAptSalePriceIndex(years), "KB Land 주간 아파트 매매가격지수");
        indexStore.upsertAll(indices);
        log.info("KB Land 주간 아파트 매매가격지수 저장 완료: years={}, rows={}", years, indices.size());
    }

    // KB Land는 매번 최근 구간 전체를 돌려주므로 정상 응답이 0행일 수 없다 — 0행은 값 필드가 바뀌어 전부 결측으로
    // 걸러진 경우라, 저장 없이 "완료"로 끝나지 않도록 실패로 던져 FAILED 알림을 받는다
    private static <T> List<T> requireRows(List<T> rows, String label) {
        if (rows.isEmpty()) {
            throw new IllegalStateException(label + " 수집 결과가 0행입니다. 응답 형식이 바뀌었는지 확인이 필요합니다.");
        }
        return rows;
    }
}
