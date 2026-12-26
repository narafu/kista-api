package com.kista.api.architecture;

import com.kista.api.ApiApplication;
import com.tngtech.archunit.ArchConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.core.NamedInterface;
import org.springframework.modulith.docs.Documenter;

import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Spring Modulith 모듈 경계 규칙")
class ModulithArchitectureTest {

    // 05 6절 규칙 1 — 모듈이 공개하는 NamedInterface는 api(다른 모듈이 부르거나 구현하는 타입)와 events뿐이다
    private static final Set<String> PUBLIC_INTERFACE_NAMES = Set.of("api", "events");
    // 통째 공개를 유지하는 예외(늘리지 않는다) — 이유는 decisions.md "NamedInterface 공개 범위(R6)"
    private static final Map<String, Set<String>> WHOLESALE_INTERFACES = Map.of("matching", Set.of("kernel"));

    private static ApplicationModules modules;

    @BeforeAll
    static void setUp() {
        // 모델 하나 — root·매매 엔진(tradingcore)·shared 모듈을 한 애플리케이션으로 검증한다
        // additionalPackages로 붙은 shared 루트는 모듈이 전부 OPEN이라 Modulith 순환 규칙이 검사할 슬라이스가 0개다 —
        // failOnEmptyShould=true(archunit.properties)가 이를 실패로 만들므로 이 호출에만 스레드 로컬로 완화한다.
        // 공허 통과는 아래 모듈 ID 집합 단언이 막는다
        modules = ArchConfiguration.withThreadLocalScope(config -> {
            config.setProperty("archRule.failOnEmptyShould", "false");
            return ApplicationModules.of(ApiApplication.class).verify();
        });
    }

    @Test
    @DisplayName("한 애플리케이션 모듈 간 의존이 허용된 방향으로만 존재하고 순환이 없다")
    void verifyModularStructure() {
        assertThat(modules.stream().map(m -> m.getIdentifier().toString()))
                .containsExactlyInAnyOrder("ops", "benchmark", "finance", "market", "notify", "user", "app",
                        "account", "broker", "calendar", "matching", "privacy", "trading", "stats",
                        "trading-notify",
                        "kernel", "contract", "platform");

        // 다이어그램 이름은 모듈 ID로 — 기본값(패키지 끝 이름)이 아니라 모듈 ID를 쓴다
        var diagram = Documenter.DiagramOptions.defaults().withDefaultDisplayName(m -> m.getIdentifier().toString());
        new Documenter(modules)
                .writeModulesAsPlantUml(diagram)
                .writeIndividualModulesAsPlantUml(diagram);
    }

    @Test
    @DisplayName("모든 모듈은 엔진·web·shared 묶음 중 정확히 하나에 든다")
    void everyModuleBelongsToExactlyOneGroup() {
        // 경계 가드(RootPackageBoundaryTest)와 RoleRoutingGuard가 루트 접두사 대신 이 묶음을 쓴다 — 새 모듈이 어느 묶음에도 없으면
        // 엔진 분류·경계 규칙에서 조용히 빠진다
        var basePackages = modules.stream().map(m -> m.getBasePackage().getName()).toList();
        assertThat(ModuleGroups.all()).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(basePackages);
    }

    @Test
    @DisplayName("CLOSED 모듈은 api·events NamedInterface만 공개한다")
    void closedModulesExposeOnlyApiAndEvents() {
        closedModules().forEach(module -> {
            var id = module.getIdentifier().toString();
            var wholesale = WHOLESALE_INTERFACES.getOrDefault(id, Set.of());
            assertThat(module.getNamedInterfaces().stream().filter(NamedInterface::isNamed).map(NamedInterface::getName))
                    .as("%s 모듈의 NamedInterface — domain·port 패키지를 통째로 열지 말고 바깥이 쓰는 타입에 @NamedInterface(\"api\")", id)
                    .allMatch(name -> PUBLIC_INTERFACE_NAMES.contains(name) || wholesale.contains(name));
        });
        assertThat(WHOLESALE_INTERFACES.keySet()).as("통째 공개 예외의 모듈이 존재한다")
                .allMatch(id -> modules.getModuleByName(id).isPresent());
    }

    @Test
    @DisplayName("CLOSED 모듈은 allowedDependencies를 선언한다")
    void closedModulesDeclareAllowedDependencies() {
        closedModules().forEach(module -> assertThat(module.getAllowedDependencies(modules).iterator().hasNext())
                .as("%s 모듈의 package-info에 @ApplicationModule(allowedDependencies = ...)가 없다 — \"모듈 :: api\" 꼴로 적는다",
                        module.getIdentifier())
                .isTrue());
    }

    private static Stream<ApplicationModule> closedModules() {
        return modules.stream().filter(module -> !module.isOpen());
    }
}
