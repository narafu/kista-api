package com.kista.tradingcore.trading.application.port.output;

import org.springframework.modulith.NamedInterface;

import java.math.BigDecimal;
import java.util.Optional;

// CNN 공포탐욕지수 — DCA FEAR_GREED 조건용 (spec 6.2). root market 모듈이 구현한다(포트 역전 — CNN 호출·검증을 한 벌로)
@NamedInterface("api")
public interface FearGreedIndexPort {

    // 조회 시점 최신 지수(소수 2자리, 0~100) — CNN 실패 시 직전 장 마감 뒤 스냅샷, 그것도 없으면 empty
    Optional<BigDecimal> latest();

    // 직전 미국 장 마감 뒤 저장된 스냅샷 값(소수 2자리) — AT_CLOSE 규칙용, DCA 백테스트와 같은 값. 없으면 empty
    Optional<BigDecimal> afterLastClose();
}
