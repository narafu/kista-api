package com.kista.api.architecture;

import com.kista.api.ApiApplication;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

// 모듈 묶음(ModuleGroups: 엔진·web·shared) 경계를 컴파일 산출물 기준으로 고정한다 —
// 의존 방향은 shared ← 엔진 ← web, shared ← web 단방향만 허용(shared가 leaf).
// 묶음은 처음에 루트 패키지(tradingcore·api·shared)와 같았고, 05 ⑦ 뒤에도 규칙의 뜻을 남기려 모듈 목록으로 적는다
class RootPackageBoundaryTest {

    private static final Path MAIN_CLASSES = Path.of("build/classes/java/main");
    private static final Path TEST_CLASSES = Path.of("build/classes/java/test");

    private static JavaClasses mainClasses() {
        var classes = new ClassFileImporter().importPath(MAIN_CLASSES);
        // 산출물 미생성 시 noClasses()가 공허하게 통과해버리는 걸 방지
        assertThat(classes).isNotEmpty();
        return classes;
    }

    private static JavaClasses testClasses() {
        var classes = new ClassFileImporter().importPath(TEST_CLASSES);
        assertThat(classes).isNotEmpty();
        return classes;
    }

    // 엔진 main이 web 묶음을 참조하지 않는지 — 이 테스트가 실패하면 엔진 → web 역방향 의존이 생긴 것
    @Test
    void tradingCoreMainMustNotDependOnApi() {
        ArchRuleDefinition.noClasses()
                .that().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.ENGINE))
                .should().dependOnClassesThat().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.WEB))
                .check(mainClasses());
    }

    // 엔진·shared 테스트 클래스도 web 묶음을 참조하지 않는다 — web 테스트 지원 코드(DomainFixtures 등)·아키텍처 가드에 기대면 안 된다
    @Test
    void tradingCoreAndSharedTestsMustNotDependOnApi() {
        ArchRuleDefinition.noClasses()
                .that().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.engineAndShared(),
                        ModuleGroups.ENGINE_TEST_SUPPORT, ModuleGroups.SHARED_TEST_SUPPORT))
                .should().dependOnClassesThat().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.WEB,
                        ModuleGroups.WEB_TEST_SUPPORT, ModuleGroups.ARCHITECTURE_TESTS))
                .check(testClasses());
    }

    // shared 테스트 클래스도 엔진을 참조하지 않는다 — shared가 leaf라는 뜻을 테스트 쪽까지 고정
    @Test
    void sharedTestsMustNotDependOnTradingCore() {
        ArchRuleDefinition.noClasses()
                .that().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.SHARED, ModuleGroups.SHARED_TEST_SUPPORT))
                .should().dependOnClassesThat().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.ENGINE, ModuleGroups.ENGINE_TEST_SUPPORT))
                .check(testClasses());
    }

    // shared(kernel+platform+contract) main이 엔진·web을 역참조하지 않는지(앱 진입점 포함)
    @Test
    void sharedMustNotDependOnTradingCoreOrApiModules() {
        ArchRuleDefinition.noClasses()
                .that().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.SHARED))
                .should().dependOnClassesThat(JavaClass.Predicates.resideInAnyPackage(ModuleGroups.tree(ModuleGroups.engineAndWeb()))
                        .or(JavaClass.Predicates.belongToAnyOf(ApiApplication.class)))
                .check(mainClasses());
    }

    // main에서 adapter.in.schedule 패키지는 scheduler role 전용 — kista-api role에는 빈이 없다.
    // .github/scripts/detect-deploy-scope.sh 가 이 패키지 변경만 있는 커밋을 deploy-scheduler 단독으로 분류하는 근거라,
    // 패키지 밖(AdminSchedulerController 제외)이 이 패키지 타입을 참조하면 kista-api가 배포 없이 낡은 코드를 실행하게 된다.
    // 게이트(@ConditionalOnWorkerRole) 누락은 SchedulerDisabledContextTest가 컨텍스트 기준으로 잡는다.
    @Test
    void schedulerRoleOnlyPackageMustNotBeReferencedFromOutside() {
        ArchRuleDefinition.noClasses()
                .that().resideOutsideOfPackage("..adapter.in.schedule..")
                .and().doNotHaveFullyQualifiedName("com.kista.api.app.AdminSchedulerController")
                .should().dependOnClassesThat().resideInAPackage("..adapter.in.schedule..")
                .check(mainClasses());
    }

    // 엔진은 root 내부 API를 호출하지 않는다 — 내부 HTTP 의존은 root→tradingcore 단방향이다. 과거 BrokerEnabledHttpAdapter/
    // StrategyCreationPolicyHttpAdapter/옛 TradingExceptionHandler가 root 내부 API를 동기 호출하던 역방향 의존이 재발하지 않도록
    // 내부 API 클라이언트 패키지(platform.internalapi) 참조 자체를 컴파일 산출물 기준으로 금지한다.
    @Test
    void tradingCoreMustNotCallRootInternalApi() {
        ArchRuleDefinition.noClasses()
                .that().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.ENGINE))
                .should().dependOnClassesThat().resideInAPackage("com.kista.shared.platform.internalapi..")
                .check(mainClasses());
    }

    // main 클래스는 모듈 패키지 아래에만 둔다(앱 진입점 하나만 예외) — ApiApplication의 스캔 목록(엔진·web 모듈)과
    // PlatformAutoConfiguration(shared)이 빈 출처를 모듈 단위로 가르는 근거. 모듈 밖 클래스는 어떤 스캔에도 안 잡힌다
    @Test
    void mainClassesStayUnderOwnRootPackages() {
        ArchRuleDefinition.classes()
                .that().doNotBelongToAnyOf(ApiApplication.class)
                .should().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.all()))
                .check(mainClasses());
    }

    // 테스트 클래스는 모듈 패키지·묶음별 테스트 지원·아키텍처 가드 아래, 또는 앱 진입점 패키지·com.kista 바로 아래(컨텍스트 테스트·테스트 부트스트랩)
    @Test
    void testClassesStayUnderOwnRootPackages() {
        ArchRuleDefinition.classes()
                .that().resideOutsideOfPackages(ModuleGroups.ROOT_TEST_PACKAGES.toArray(String[]::new))
                .should().resideInAnyPackage(ModuleGroups.tree(ModuleGroups.all(), ModuleGroups.ENGINE_TEST_SUPPORT,
                        ModuleGroups.WEB_TEST_SUPPORT, ModuleGroups.SHARED_TEST_SUPPORT, ModuleGroups.ARCHITECTURE_TESTS))
                .check(testClasses());
    }
}
