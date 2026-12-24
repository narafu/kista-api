package com.kista.tradingcore.broker.adapter.out.internal;

// 401 복구 결과 — freshlyIssued=false는 이미 캐시나 다른 인스턴스가 저장해 둔 토큰을 재사용한
// 경우(전파 지연 위험 없음), true는 방금 발급되었거나 그에 준하는 경우(호출부가 백오프를 고려할 수 있음).
// 재시도 횟수·백오프 여부는 각 브로커의 HttpClient가 정한다
public record RecoveredToken(String accessToken, boolean freshlyIssued) {}
