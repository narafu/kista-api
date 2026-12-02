package com.kista.shared.platform.role;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// 엔진(worker) 전용으로 분류하는 root 컨트롤러 마커 — 빈은 두 role에 다 떠 OpenAPI 스펙에는 남고, web으로 온 요청만 RoleRoutingGuard가 503 WRONG_ROLE로 거절한다
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface EngineEndpoint {
}
