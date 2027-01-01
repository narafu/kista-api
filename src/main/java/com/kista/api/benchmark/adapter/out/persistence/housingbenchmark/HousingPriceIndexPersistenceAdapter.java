package com.kista.api.benchmark.adapter.out.persistence.housingbenchmark;

import com.kista.api.benchmark.domain.model.HousingBenchmarkRegion;
import com.kista.api.benchmark.domain.model.HousingPriceIndex;
import com.kista.api.benchmark.application.port.output.HousingPriceIndexPort;
import com.kista.shared.platform.persistence.UuidV7;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;

@Component
@RequiredArgsConstructor
public class HousingPriceIndexPersistenceAdapter implements HousingPriceIndexPort {

    private static final int BATCH_SIZE = 1000; // 주간 지수는 지역 25개 × 20년치라 약 21,900행 — 단일 batchUpdate 방지 위해 청킹

    private final HousingPriceIndexJpaRepository repository;
    private final JdbcTemplate jdbcTemplate;

    @Override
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

        // BATCH_SIZE씩 잘라 batch마다 한 번 왕복한다(Spring 7.1에서 batchSize를 받는 오버로드가 폐기돼 청킹을 직접 한다)
        for (int from = 0; from < indices.size(); from += BATCH_SIZE) {
            List<HousingPriceIndex> chunk = indices.subList(from, Math.min(from + BATCH_SIZE, indices.size()));
            jdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    HousingPriceIndex index = chunk.get(i);
                    ps.setObject(1, UuidV7.next()); // PK — 충돌(update) 시엔 무시된다
                    ps.setString(2, index.source());
                    ps.setString(3, index.metricCode());
                    ps.setString(4, index.regionCode());
                    ps.setString(5, index.regionName());
                    ps.setObject(6, index.baseDate());
                    ps.setBigDecimal(7, index.indexValue());
                    ps.setObject(8, index.sourceUpdatedDate());
                    ps.setTimestamp(9, Timestamp.from(index.fetchedAt()));
                }

                @Override
                public int getBatchSize() {
                    return chunk.size();
                }
            });
        }
    }

    @Override
    public List<HousingPriceIndex> findByMetricCodeAndRegionCodeAndBaseDateBetween(
            String metricCode, String regionCode, LocalDate from, LocalDate to) {
        return repository.findByMetricCodeAndRegionCodeAndBaseDateBetweenOrderByBaseDateAsc(
                        metricCode, regionCode, from, to)
                .stream()
                .map(HousingPriceIndexEntity::toDomain)
                .toList();
    }

    @Override
    public List<HousingBenchmarkRegion> findDistinctRegions(String metricCode) {
        return repository.findDistinctRegionsByMetricCode(metricCode);
    }
}
