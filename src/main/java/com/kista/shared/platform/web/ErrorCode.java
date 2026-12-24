package com.kista.shared.platform.web;

// ProblemDetail "code" 확장 프로퍼티 값 — kista-ui가 분기·문구 매핑에 쓰는 공개 계약(openapi.json components.schemas.ErrorCode).
// 상수 이름 변경·삭제 금지: 의미가 바뀌면 새 상수를 추가한다
public enum ErrorCode {
    BROKER_UNAVAILABLE,          // 503 증권사 API 장애
    BROKER_CREDENTIAL_INVALID,   // 422 증권사 API 키 오류
    BROKER_PERMISSION_DENIED,    // 422 증권사 API 키 권한 부족 (메리츠)
    BROKER_RATE_LIMITED,         // 429 증권사 API 호출 한도 초과
    DUPLICATE_ACCOUNT,           // 409 이미 등록된 증권 계좌
    ALREADY_ORDERED_TODAY,       // 409 발행처 없음(2026-11 바로 주문 삭제), kista-ui 계약상 보존
    DCA_MANUAL_EXECUTION_UNSUPPORTED, // 409 발행처 없음(2026-11 바로 주문 삭제), kista-ui 계약상 보존
    ORDER_NOT_CANCELLABLE,       // 409 취소 불가 상태의 주문
    MONTH_CLOSED,                // 409 기록 점검 완료(마감)된 달의 가계부 쓰기
    RESTORE_BLOCKED,             // 409 가계부 삭제 실행 취소가 상태 충돌로 막힘(연결 계좌·상위 카테고리 삭제, 입력자 탈퇴 — 사유는 detail)
    ACCESS_DENIED,               // 403 소유·권한 위반
    COOLDOWN_ACTIVE,             // 429 재신청 대기 시간 미경과
    TRADING_CORE_UNAVAILABLE,    // 503 매매 서버(trading-core) 도달 실패
    WRONG_ROLE,                  // 503 이 서버 role이 처리하지 않는 경로로 온 요청
    ENGINE_RESTARTING,           // 503 kista-worker 재시작 중 — Caddy handle_errors(deploy/server/caddy/kista-api.caddy)
    CONSENT_REQUIRED,            // 403 약관 동의가 없어 막힌 요청(JwtAuthFilter)
    CONSENT_VERSION_CHANGED,     // 409 동의하려는 약관이 시행 중인 버전이 아님 — currentVersion 프로퍼티
    SIGNUP_NOT_CANCELLABLE,      // 409 가입 신청을 마쳤거나 데이터가 있어 가입 취소 불가
    SIGNUP_INCOMPLETE,           // 409 약관 동의 전 사용자를 승인·반려하려 함
    BROKER_CALL_FAILED           // 502 증권사·시세 호출의 예상 밖 실패(BrokerCallGuard.wrap) — 재시작 안내(502·503)와 구분하는 code
}
