package com.kista.api.benchmark.adapter.out.persistence.housingbenchmark;

import com.kista.api.benchmark.domain.model.HousingBenchmarkRegion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

interface HousingBenchmarkPriceJpaRepository extends JpaRepository<HousingBenchmarkPriceEntity, UUID> {
    List<HousingBenchmarkPriceEntity> findByMetricCodeAndRegionCodeAndBaseMonthBetweenOrderByBaseMonthAsc(
            String metricCode, String regionCode, LocalDate from, LocalDate to);

    // 지표별 실제 수집된 지역 카탈로그 — KB Land 응답이 결정하는 값이라 하드코딩 금지.
    // 지역명은 코드마다 가장 최근 행의 것 하나 — KB가 이름을 바꾸면 과거 행은 옛 이름으로 남아 코드가 두 번 나오기 때문
    @Query("select distinct new com.kista.api.benchmark.domain.model.HousingBenchmarkRegion(e.regionCode, e.regionName) "
            + "from HousingBenchmarkPriceEntity e where e.metricCode = :metricCode "
            + "and e.baseMonth = (select max(l.baseMonth) from HousingBenchmarkPriceEntity l "
            + "where l.metricCode = e.metricCode and l.regionCode = e.regionCode) "
            + "order by e.regionCode")
    List<HousingBenchmarkRegion> findDistinctRegionsByMetricCode(@Param("metricCode") String metricCode);
}
