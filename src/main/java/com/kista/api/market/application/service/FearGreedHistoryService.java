package com.kista.api.market.application.service;

import com.kista.api.market.adapter.out.persistence.feargreed.FearGreedSnapshotStore;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import com.kista.api.market.domain.model.FearGreedSource;
import com.kista.tradingcore.stats.application.port.output.FearGreedHistoryPort;
import com.kista.tradingcore.stats.domain.model.FearGreedReading;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

// trading-core가 정의한 FearGreedHistoryPort의 root 구현(포트 역전) — DCA 백테스트에 CNN 공포탐욕 DB 스냅샷을 그대로 넘긴다.
// CNN 이력 API는 사후 수정돼 쓰지 않는다(decisions.md) — 실거래가 본 값과 같은 스냅샷만 쓴다
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
class FearGreedHistoryService implements FearGreedHistoryPort {


    private final FearGreedSnapshotStore fearGreedSnapshotStore;

    @Override
    public List<FearGreedReading> findSince(Instant since) {
        // 정수 지수를 BigDecimal로 바꿔 DCA 조건 평가 타입에 맞춘다
        return fearGreedSnapshotStore.findBySourceSince(FearGreedSource.CNN, since).stream()
                .map(snapshot -> new FearGreedReading(snapshot.snapshotDate(), BigDecimal.valueOf(snapshot.value())))
                .toList();
    }

    @Override
    public @Nullable Instant earliest() {
        // 이력이 비어 있으면 null — 호출부가 공포탐욕 조건을 400으로 거부한다
        return fearGreedSnapshotStore.findEarliestSnapshotDate(FearGreedSource.CNN).orElse(null);
    }
}
