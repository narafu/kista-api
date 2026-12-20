package com.kista.api.benchmark.domain.model;

// 비교할 벤치마크 — 아파트 지역 매매가격지수(지역 코드)나 ETF(심볼) 중 하나. 생성 시점에 필수값을 검증한다
public sealed interface BenchmarkTarget {

    BenchmarkAssetType assetType();

    record Housing(String regionCode) implements BenchmarkTarget {
        public Housing {
            if (regionCode == null || regionCode.isBlank()) {
                throw new IllegalArgumentException("지역 코드는 비어 있을 수 없습니다.");
            }
        }

        @Override
        public BenchmarkAssetType assetType() {
            return BenchmarkAssetType.HOUSING;
        }
    }

    record Etf(EtfBenchmarkSymbol symbol) implements BenchmarkTarget {
        public Etf {
            if (symbol == null) {
                throw new IllegalArgumentException("ETF 비교에는 심볼이 필요합니다.");
            }
        }

        @Override
        public BenchmarkAssetType assetType() {
            return BenchmarkAssetType.ETF;
        }
    }
}
