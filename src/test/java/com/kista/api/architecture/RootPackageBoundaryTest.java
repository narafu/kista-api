package com.kista.api.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

// 한 Gradle 프로젝트의 세 루트 패키지(com.kista.api·tradingcore·shared) 경계를 컴파일 산출물 기준으로 고정한다 —
// 의존 방향은 shared ← tradingcore ← api(root), shared ← api 단방향만 허용(shared가 leaf)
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

    // tradingcore main이 com.kista.api 전체를 참조하지 않는지 — 이 테스트가 실패하면 tradingcore → api 역방향 의존이 생긴 것
    @Test
    void tradingCoreMainMustNotDependOnApi() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.kista.tradingcore..")
                .should().dependOnClassesThat().resideInAPackage("com.kista.api..")
                .check(mainClasses());
    }

    // tradingcore·shared 테스트 클래스도 com.kista.api를 참조하지 않는다 — api 테스트 지원 코드(DomainFixtures 등)에 기대면 안 된다
    @Test
    void tradingCoreAndSharedTestsMustNotDependOnApi() {
        ArchRuleDefinition.noClasses()
                .that().resideInAnyPackage("com.kista.tradingcore..", "com.kista.shared..")
                .should().dependOnClassesThat().resideInAPackage("com.kista.api..")
                .check(testClasses());
    }

    // api 테스트는 tradingcore 테스트 지원 코드(TradingFixtures 등, tradingcore.support)를 쓰지 않는다 —
    // 옛 "root 테스트는 trading-core testFixtures 금지"의 뜻
    @Test
    void apiTestsMustNotDependOnTradingCoreTestSupport() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.kista.api..")
                .should().dependOnClassesThat().resideInAPackage("com.kista.tradingcore.support..")
                .check(testClasses());
    }

    // shared 테스트 클래스도 tradingcore를 참조하지 않는다 — shared가 leaf라는 뜻을 테스트 쪽까지 고정
    @Test
    void sharedTestsMustNotDependOnTradingCore() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.kista.shared..")
                .should().dependOnClassesThat().resideInAPackage("com.kista.tradingcore..")
                .check(testClasses());
    }

    // shared(kernel+platform+contract) main이 tradingcore·api를 역참조하지 않는지
    @Test
    void sharedMustNotDependOnTradingCoreOrApiModules() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.kista.shared..")
                .should().dependOnClassesThat().resideInAnyPackage("com.kista.api..", "com.kista.tradingcore..")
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
                .and().doNotHaveFullyQualifiedName("com.kista.api.web.AdminSchedulerController")
                .should().dependOnClassesThat().resideInAPackage("..adapter.in.schedule..")
                .check(mainClasses());
    }

    // tradingcore는 root 내부 API를 호출하지 않는다 — 내부 HTTP 의존은 root→tradingcore 단방향이다. 과거 BrokerEnabledHttpAdapter/
    // StrategyCreationPolicyHttpAdapter/옛 TradingExceptionHandler가 root 내부 API를 동기 호출하던 역방향 의존이 재발하지 않도록
    // 내부 API 클라이언트 패키지(platform.internalapi) 참조 자체를 컴파일 산출물 기준으로 금지한다.
    @Test
    void tradingCoreMustNotCallRootInternalApi() {
        ArchRuleDefinition.noClasses()
                .that().resideInAPackage("com.kista.tradingcore..")
                .should().dependOnClassesThat().resideInAPackage("com.kista.shared.platform.internalapi..")
                .check(mainClasses());
    }

    // main 클래스는 세 루트 패키지 아래에만 둔다 — ApiApplication의 스캔 목록(com.kista.api·com.kista.tradingcore)과
    // PlatformAutoConfiguration(com.kista.shared)이 빈 출처를 루트 패키지 단위로 가르는 근거
    @Test
    void mainClassesStayUnderOwnRootPackages() {
        ArchRuleDefinition.classes().should()
                .resideInAnyPackage("com.kista.api..", "com.kista.tradingcore..", "com.kista.shared..")
                .check(mainClasses());
    }

    // 테스트 클래스도 같다 — 테스트 부트스트랩 KistaTestApplication(com.kista, 어떤 스캔에도 안 잡힘)만 예외
    @Test
    void testClassesStayUnderOwnRootPackages() {
        ArchRuleDefinition.classes()
                .that().doNotHaveFullyQualifiedName("com.kista.KistaTestApplication")
                .should().resideInAnyPackage("com.kista.api..", "com.kista.tradingcore..", "com.kista.shared..")
                .check(testClasses());
    }
}
