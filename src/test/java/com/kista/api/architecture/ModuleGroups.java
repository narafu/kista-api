package com.kista.api.architecture;

import com.kista.api.ApiApplication;
import com.kista.shared.platform.role.EngineModules;

import java.util.List;
import java.util.stream.Stream;

// 모듈 묶음 — 경계 가드가 루트 패키지(api·tradingcore·shared) 접두사 대신 이 목록으로 의존 방향을 말한다.
// 05 ⑦(패키지 루트를 com.kista.<모듈>로) 뒤에는 루트 접두사가 사라지므로, 규칙의 뜻(엔진 → web 금지, shared는 leaf)을 묶음으로 남긴다.
// 엔진 = EngineModules(main SSOT, RoleRoutingGuard 분류와 같다). 모든 @ApplicationModule이 셋 중 정확히 하나에 드는지는 ModuleGroupsTest가 본다
public final class ModuleGroups {

    public static final List<String> ENGINE = EngineModules.PACKAGES;
    public static final List<String> WEB = List.of(
            "com.kista.api.app",
            "com.kista.api.benchmark",
            "com.kista.api.finance",
            "com.kista.api.market",
            "com.kista.api.notify",
            "com.kista.api.ops",
            "com.kista.api.user");
    public static final List<String> SHARED = List.of(
            "com.kista.shared.contract",
            "com.kista.shared.kernel",
            "com.kista.shared.platform");

    // 묶음별 테스트 지원 패키지 — 엔진·shared 테스트가 web 테스트 지원(DomainFixtures 등)에 기대지 않게 가른다
    static final String ENGINE_TEST_SUPPORT = "com.kista.tradingcore.support";
    static final String WEB_TEST_SUPPORT = "com.kista.api.support";
    static final String SHARED_TEST_SUPPORT = "com.kista.shared.support";
    // web 묶음에 속하는 테스트 전용 패키지(아키텍처 가드)
    static final String ARCHITECTURE_TESTS = "com.kista.api.architecture";

    // 모듈 밖 테스트 클래스가 놓이는 패키지(정확히 그 패키지, 하위 제외) — com.kista와 앱 진입점 패키지(⑦ 뒤에는 둘이 같다)
    static final List<String> ROOT_TEST_PACKAGES = Stream.of("com.kista", ApiApplication.class.getPackageName()).distinct().toList();

    private ModuleGroups() {
    }

    public static List<String> all() {
        return Stream.of(ENGINE, WEB, SHARED).flatMap(List::stream).toList();
    }

    public static List<String> engineAndShared() {
        return Stream.of(ENGINE, SHARED).flatMap(List::stream).toList();
    }

    public static List<String> engineAndWeb() {
        return Stream.of(ENGINE, WEB).flatMap(List::stream).toList();
    }

    // ArchUnit 패키지 식별자 — "pkg.."(그 패키지와 하위)
    static String[] tree(List<String> packages) {
        return packages.stream().map(p -> p + "..").toArray(String[]::new);
    }

    static String[] tree(List<String> packages, String... more) {
        return Stream.concat(packages.stream(), Stream.of(more)).map(p -> p + "..").toArray(String[]::new);
    }

    // 클래스 이름이 속한 모듈 패키지 — 없으면 null
    static String moduleOf(String className) {
        return all().stream().filter(p -> className.startsWith(p + ".")).findFirst().orElse(null);
    }
}
