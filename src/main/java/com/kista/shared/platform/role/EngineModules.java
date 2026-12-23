package com.kista.shared.platform.role;

import java.util.List;

// 매매 엔진(kista-worker) 모듈 패키지 목록 — RoleRoutingGuard의 엔진 분류와 경계·라우팅 가드(CaddyRoutingTest 등)가 함께 쓰는 SSOT.
// 05 1-2 표의 엔진 = 지금의 trading-core 8개 모듈. 05 ⑦(패키지 루트를 com.kista.<모듈>로)이 루트 접두사를 없애도 분류가 그대로 남도록
// 루트가 아니라 모듈 단위로 적는다. 모든 모듈이 엔진·web·shared 중 하나에 드는지는 ModuleGroupsTest가 본다
public final class EngineModules {

    public static final List<String> PACKAGES = List.of(
            "com.kista.tradingcore.account",
            "com.kista.tradingcore.broker",
            "com.kista.tradingcore.calendar",
            "com.kista.tradingcore.matching",
            "com.kista.tradingcore.notify",
            "com.kista.tradingcore.privacy",
            "com.kista.tradingcore.stats",
            "com.kista.tradingcore.trading");

    private EngineModules() {
    }

    // 클래스(FQCN)가 엔진 모듈 패키지나 그 하위에 있는지 — 접두사만 같은 형제 패키지(trading → tradingfoo)는 아니다
    public static boolean contains(String className) {
        return PACKAGES.stream().anyMatch(p -> className.startsWith(p + "."));
    }
}
