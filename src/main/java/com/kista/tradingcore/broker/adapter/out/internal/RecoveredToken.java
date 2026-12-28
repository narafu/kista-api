package com.kista.tradingcore.broker.adapter.out.internal;

// 401 복구 결과 — freshlyIssued=false는 다른 스레드(또는 연결 테스트)가 먼저 캐시에 넣어 둔 토큰을 재사용한
// 경우(전파 지연 위험 없음), true는 방금 발급되었거나 그에 준하는 경우(호출부가 백오프를 고려할 수 있음).
// 재시도 횟수·백오프 여부는 각 브로커의 HttpClient가 정한다
public record RecoveredToken(String accessToken, boolean freshlyIssued) {}
