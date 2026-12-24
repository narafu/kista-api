package com.kista.api.user.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

// 동의가 필요한 이유 — AT의 consent 클레임 값이고 platform JwtAuthFilter가 같은 이름을 읽는다
@Getter
@NamedInterface("api") // 앱셸 메타 번들이 싣는다
@RequiredArgsConstructor
public enum ConsentKind {
    SIGNUP("신규 가입"), // 동의해야 가입 신청이 끝나는 신규 — 바로 차단
    EXISTING("기존 회원"); // 새 약관에 아직 동의하지 않은 기존 회원 — 기한까지 허용

    private final String label; // 화면 표시 이름
}
