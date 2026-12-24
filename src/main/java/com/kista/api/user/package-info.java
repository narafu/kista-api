// user(+auth) 애그리게이트(가입·승인·프로필·설정 + JWT/RefreshToken/블랙리스트/카카오 OAuth) 모듈 —
// "events"(application.event)와 타입 단위 "api"(UserService·바깥이 쓰는 포트·값)만 공개 계약,
// application.service·adapter·config는 internal.
// 옛 User nested enum 중 UserRole/UserStatus + NotificationType은 여러 모듈이 공유해 com.kista.shared.kernel로 이관됨.
// NotificationChannel은 notify(채널 라우팅)도 소비해 shared.kernel로 승격됐다(2026-09-30).
@org.springframework.modulith.ApplicationModule(
    id = "user",
    allowedDependencies = {
        "account :: api",
        "trading :: api",
        "kernel",
        "platform"
    }
)
package com.kista.api.user;
