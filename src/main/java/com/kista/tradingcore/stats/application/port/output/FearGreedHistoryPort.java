package com.kista.tradingcore.stats.application.port.output;

import com.kista.tradingcore.stats.domain.model.FearGreedReading;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.NamedInterface;

import java.time.Instant;
import java.util.List;

// DCA 백테스트용 CNN 공포탐욕지수 이력 — root market 모듈의 DB 스냅샷을 root가 구현해 준다(trading-core는 root를 호출할 수 없다)
@NamedInterface("api")
public interface FearGreedHistoryPort {

    // since(포함) 이후 수집분을 시각 오름차순으로 — 수집 실패·사후 수정 없는 시점 값(스냅샷)만
    List<FearGreedReading> findSince(Instant since);

    // 가장 이른 수집 시각 — 데이터가 없으면 null
    @Nullable Instant earliest();
}
