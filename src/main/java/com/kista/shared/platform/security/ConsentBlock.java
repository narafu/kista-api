package com.kista.shared.platform.security;

// 약관 동의가 없어 막힌 상태 — 상태마다 SecurityRoutePolicy가 열어 둘 경로를 정한다
public enum ConsentBlock {
    SIGNUP, // 동의해야 가입 신청이 끝나는 신규
    OVERDUE // 동의 기한이 지난 기존 회원
}
