package com.kista.api.user.application.event;

import java.util.UUID;

// 사용자의 세션이 끝났다(로그아웃·전체 세션 폐기·탈퇴) — 받는 쪽은 커밋된 뒤에 열린 연결을 닫는다
public record UserSessionsEndedEvent(UUID userId) {}
