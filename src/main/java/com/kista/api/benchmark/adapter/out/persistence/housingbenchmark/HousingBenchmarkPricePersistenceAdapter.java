package com.kista.api.benchmark.adapter.out.persistence.housingbenchmark;

import com.kista.api.benchmark.domain.model.HousingBenchmarkPrice;
import com.kista.api.benchmark.domain.model.HousingBenchmarkRegion;
import com.kista.api.benchmark.application.port.output.HousingBenchmarkPricePort;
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
public class HousingBenchmarkPricePersistenceAdapter implements HousingBenchmarkPricePort {

    private final HousingBenchmarkPriceJpaRepository repository;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public void upsertAll(List<HousingBenchmarkPrice> prices) {
        // KB Land는 과거 기준 월 값이 보정될 수 있어 자연키 충돌 시 최신 응답으로 갱신한다.
        // batchUpdate로 1회 왕복으로 처리 (행마다 개별 update 제거)
        String sql = """
                INSERT INTO kista_ref.housing_benchmark_prices (
                    id,
                    source,
                    metric_code,
                    region_code,
                    region_name,
                    base_month,
                    first_quintile_price,
                    second_quintile_price,
                    third_quintile_price,
                    fourth_quintile_price,
                    fifth_quintile_price,
                    fifth_quintile_ratio,
                    source_updated_date,
                    fetched_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (source, metric_code, region_code, base_month) DO UPDATE
                   SET region_name = EXCLUDED.region_name,
                       first_quintile_price = EXCLUDED.first_quintile_price,
                       second_quintile_price = EXCLUDED.second_quintile_price,
                       third_quintile_price = EXCLUDED.third_quintile_price,
                       fourth_quintile_price = EXCLUDED.fourth_quintile_price,
                       fifth_quintile_price = EXCLUDED.fifth_quintile_price,
                       fifth_quintile_ratio = EXCLUDED.fifth_quintile_ratio,
                       source_updated_date = EXCLUDED.source_updated_date,
                       fetched_at = EXCLUDED.fetched_at,
                       updated_at = now()
                """;

        // 전체 목록을 한 번의 batch로 보낸다(Spring 7.1에서 batchSize를 받는 오버로드가 폐기됨)
        jdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                HousingBenchmarkPrice price = prices.get(i);
                ps.setObject(1, UuidV7.next()); // PK — 충돌(update) 시엔 무시된다
                ps.setString(2, price.source());
                ps.setString(3, price.metricCode());
                ps.setString(4, price.regionCode());
                ps.setString(5, price.regionName());
                ps.setObject(6, price.baseMonth());
                ps.setBigDecimal(7, price.firstQuintilePrice());
                ps.setBigDecimal(8, price.secondQuintilePrice());
                ps.setBigDecimal(9, price.thirdQuintilePrice());
                ps.setBigDecimal(10, price.fourthQuintilePrice());
                ps.setBigDecimal(11, price.fifthQuintilePrice());
                ps.setBigDecimal(12, price.fifthQuintileRatio());
                ps.setObject(13, price.sourceUpdatedDate());
                ps.setTimestamp(14, Timestamp.from(price.fetchedAt()));
            }

            @Override
            public int getBatchSize() {
                return prices.size();
            }
        });
    }

    @Override
    public List<HousingBenchmarkPrice> findByMetricCodeAndRegionCodeAndBaseMonthBetween(
            String metricCode, String regionCode, LocalDate from, LocalDate to) {
        return repository.findByMetricCodeAndRegionCodeAndBaseMonthBetweenOrderByBaseMonthAsc(
                        metricCode, regionCode, from, to)
                .stream()
                .map(HousingBenchmarkPriceEntity::toDomain)
                .toList();
    }

    @Override
    public List<HousingBenchmarkRegion> findDistinctRegions(String metricCode) {
        return repository.findDistinctRegionsByMetricCode(metricCode);
    }
}
