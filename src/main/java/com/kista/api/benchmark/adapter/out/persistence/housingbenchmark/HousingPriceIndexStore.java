package com.kista.api.benchmark.adapter.out.persistence.housingbenchmark;

import com.kista.api.benchmark.domain.model.HousingBenchmarkRegion;
import com.kista.api.benchmark.domain.model.HousingPriceIndex;
import com.kista.shared.platform.persistence.UuidV7;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;

@Component
@RequiredArgsConstructor
public class HousingPriceIndexStore {

    private static final int BATCH_SIZE = 1000; // 주간 지수는 지역 25개 × 20년치라 약 21,900행 — 단일 batchUpdate 방지 위해 청킹

    private final HousingPriceIndexJpaRepository repository;
    private final JdbcTemplate jdbcTemplate;

    // 자연키(source+metric+region+baseDate) 기준 저장 또는 갱신
    public void upsertAll(List<HousingPriceIndex> indices) {
        // KB Land는 과거 기준일 값이 보정될 수 있어 자연키 충돌 시 최신 응답으로 갱신한다.
        String sql = """
                INSERT INTO kista_ref.housing_price_indices (
                    id,
                    source,
                    metric_code,
                    region_code,
                    region_name,
                    base_date,
                    index_value,
                    source_updated_date,
                    fetched_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (source, metric_code, region_code, base_date) DO UPDATE
                   SET region_name = EXCLUDED.region_name,
                       index_value = EXCLUDED.index_value,
                       source_updated_date = EXCLUDED.source_updated_date,
                       fetched_at = EXCLUDED.fetched_at,
                       updated_at = now()
                """;

        // batchSize를 넘기면 JdbcTemplate이 내부적으로 그 크기마다 flush하므로 별도 청킹 루프 불필요
        jdbcTemplate.batchUpdate(sql, indices, BATCH_SIZE, (ps, index) -> {
            ps.setObject(1, UuidV7.next()); // PK — 충돌(update) 시엔 무시된다
            ps.setString(2, index.source());
            ps.setString(3, index.metricCode());
            ps.setString(4, index.regionCode());
            ps.setString(5, index.regionName());
            ps.setObject(6, index.baseDate());
            ps.setBigDecimal(7, index.indexValue());
            ps.setObject(8, index.sourceUpdatedDate());
            ps.setTimestamp(9, Timestamp.from(index.fetchedAt()));
        });
    }

    // 통계 화면 연결을 위한 저장분 조회
    public List<HousingPriceIndex> findByMetricCodeAndRegionCodeAndBaseDateBetween(
            String metricCode, String regionCode, LocalDate from, LocalDate to) {
        return repository.findByMetricCodeAndRegionCodeAndBaseDateBetweenOrderByBaseDateAsc(
                        metricCode, regionCode, from, to)
                .stream()
                .map(HousingPriceIndexEntity::toDomain)
                .toList();
    }

    // 실제 수집된 지역 카탈로그 (source+metric 기준 distinct region_code/region_name)
    public List<HousingBenchmarkRegion> findDistinctRegions(String metricCode) {
        return repository.findDistinctRegionsByMetricCode(metricCode);
    }
}
