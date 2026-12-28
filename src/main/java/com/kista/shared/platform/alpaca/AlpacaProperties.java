package com.kista.shared.platform.alpaca;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

// Alpaca 접속 설정 한 벌 — trading-core의 휴장일·백테스트 일봉·공용 시세 어댑터와 benchmark 지수 종가 어댑터가 함께 쓴다(모듈마다 따로 선언하지 않는다)
// 키가 비면 휴장일 갱신과 확정 종가 조회가 실행 중에 401로 실패하므로 기동을 실패시킨다
@Validated
@ConfigurationProperties(prefix = "alpaca")
public record AlpacaProperties(
        @NotBlank String baseUrl,     // 거래 API(휴장일 캘린더)
        @NotBlank String apiKey,      // APCA-API-KEY-ID
        @NotBlank String apiSecret,   // APCA-API-SECRET-KEY
        @NotBlank String dataBaseUrl  // 시세 API(일봉·스냅샷)
) {}
