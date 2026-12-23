package com.kista.tradingcore.broker.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.springframework.modulith.NamedInterface;

// 증권사별 신규 계좌 등록·연결 테스트 허용 정책 — ops RuntimeSettings.brokers() 값 타입.
// 저장·편집은 ops, 집행은 AccountService.register()가 BrokerEnabledPort로 읽어서 한다.
@NullMarked
@NamedInterface("api")
@Schema(name = "BrokerResponse") // 스키마 이름은 kista-ui 생성 타입 계약
public record BrokerSettings(
        @Schema(description = "증권사 신규 계좌 등록 허용 여부")
        boolean enabled
) {
}
