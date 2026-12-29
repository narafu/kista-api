package com.kista.api.architecture;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.role.EngineEndpoint;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

// 05 1-1·1-4: 원장을 바꾸거나 브로커를 부르는 엔진 코드는 worker에서만 돈다. web role에서 도는 com.kista.api 코드가
// 엔진(com.kista.tradingcore)을 프로세스 안에서 부르는 것은 DB 읽기 전용 조회만 허용하고, 그 목록을 여기 고정한다.
// 규칙은 RoleRoutingGuard의 판정(엔진 = tradingcore 패키지·@EngineEndpoint·@ConditionalOnWorkerRole)과 같은 기준을 쓴다.
//
// 판정은 메서드·생성자 단위다. worker 쪽 = @EngineEndpoint·@ConditionalOnWorkerRole 클래스의 것, 또는 main 코드의 호출처가
// 하나 이상 있고 모두 worker 쪽·tradingcore인 것(예: MarketHolidayService는 @EngineEndpoint MarketHolidayController만 불러
// worker 쪽이다. AdminAccountAssembler는 toResponsesWithLedger만 worker 쪽이다 — web 컨트롤러가 부르기 시작하면 web 쪽이 되어 검사된다).
// 나머지 api 코드 단위(web 쪽)가 tradingcore에 하는 접근(메서드·생성자 호출·참조, 필드 접근)은 domain 패키지(외부 레이어
// 의존 0 — HexagonalArchitectureTest.domain_must_not_depend_on_outer_layers)이거나 아래 화이트리스트에 있어야 한다.
// 포트 구현(implements, RuntimeSettingsService 등 포트 역전)은 엔진이 api를 부르는 방향이라 대상이 아니다.
//
// 이 테스트가 보지 못하는 길: 스프링 이벤트. web이 발행한 이벤트를 엔진 리스너가 들으면 엔진 코드가 web에서 돈다 —
// 지금은 UserDeletedEvent → TradingUserCascadeListener(탈퇴 시 미체결 취소) 하나이고 questions.md Q-29에서 허용했다.
class RoleBoundaryTest {

    private static final String API = "com.kista.api.";
    private static final String ENGINE = "com.kista.tradingcore.";

    // web 쪽이 부를 수 있는 엔진 메서드("클래스 FQCN#메서드" → 이유). 전부 DB 읽기 전용이다 — 새로 넣을 때도 읽기 전용만, 이유를 적는다(05 9절).
    private static final Map<String, String> WEB_TO_ENGINE_WHITELIST = Map.of(
            "com.kista.tradingcore.account.application.port.output.AccountPort#countAll",
            "관리자 대시보드 계좌 수(AdminQueryService.getStats)",
            "com.kista.tradingcore.account.application.port.output.AccountPort#findPage",
            "관리자 사용자별 계좌·이상 징후의 계좌 목록(AdminQueryService.findAccounts)",
            "com.kista.tradingcore.trading.application.port.output.StrategyPort#findByAccountIds",
            "관리자 계좌 응답의 전략 목록·이상 징후의 일시정지 판정(AdminQueryService.listStrategiesByAccountIds)",
            "com.kista.tradingcore.trading.application.port.output.OrderPort#findDistinctAccountIdsByTradeDateBetween",
            "이상 징후의 거래 없는 계좌 판정(AdminQueryService.getAnomalies)",
            "com.kista.tradingcore.stats.application.service.InvestmentPointsQueryService#fetch",
            "벤치마크 비교의 투자 지점 — 계좌·전략·사이클·원장 포트 읽기만 한다(BenchmarkService, questions.md Q-37)");

    private static JavaClasses mainClasses;

    @BeforeAll
    static void setUp() {
        mainClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.kista");
        assertThat(mainClasses).isNotEmpty();
    }

    @Test
    @DisplayName("web role의 api 코드는 엔진을 화이트리스트에 적은 읽기 전용 메서드로만 부른다")
    void web_role_code_calls_engine_only_through_whitelist() {
        Set<String> violations = new TreeSet<>();
        Set<String> used = new HashSet<>();
        for (JavaCodeUnit origin : webSideUnits()) {
            for (JavaAccess<?> access : origin.getAccessesFromSelf()) {
                JavaClass target = access.getTargetOwner();
                if (!target.getName().startsWith(ENGINE) || isDomain(target)) continue;
                String key = target.getName() + "#" + access.getName();
                if (WEB_TO_ENGINE_WHITELIST.containsKey(key)) {
                    used.add(key);
                } else {
                    violations.add(key + " <- " + origin.getFullName());
                }
            }
        }
        assertThat(violations).as("web 쪽 api 코드가 화이트리스트 밖 엔진 메서드를 부른다(쓰기·브로커 호출은 worker로)").isEmpty();
        assertThat(used).as("쓰이지 않는 화이트리스트 항목 — 지운다").containsExactlyInAnyOrderElementsOf(WEB_TO_ENGINE_WHITELIST.keySet());
    }

    @Test
    @DisplayName("web role의 api 코드는 worker 전용 빈(@ConditionalOnWorkerRole)을 부르지 않는다 — web 컨텍스트에는 그 빈이 없다")
    void web_role_code_must_not_call_worker_only_beans() {
        Set<String> violations = new TreeSet<>();
        for (JavaCodeUnit origin : webSideUnits()) {
            for (JavaAccess<?> access : origin.getAccessesFromSelf()) {
                if (isWorkerAnnotated(access.getTargetOwner())) {
                    violations.add(access.getTargetOwner().getName() + "#" + access.getName() + " <- " + origin.getFullName());
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    // web 쪽 코드 단위(메서드·생성자) — api 클래스의 코드 단위 가운데 worker 쪽이 아닌 것
    private static List<JavaCodeUnit> webSideUnits() {
        Set<JavaCodeUnit> workerSide = workerSideApiUnits();
        return mainClasses.stream()
                .filter(RoleBoundaryTest::isApi)
                .flatMap(c -> c.getCodeUnits().stream())
                .filter(u -> !workerSide.contains(u))
                .toList();
    }

    // worker 쪽 코드 단위 — 애너테이션이 붙은 클래스의 것에서 시작해, 호출처가 하나 이상 있고 모두 worker 쪽·엔진인 것을
    // 더 이상 늘지 않을 때까지 더한다. 호출처가 없는 것(스프링이 부르는 핸들러·생성자·리스너, 인터페이스로만 불리는 구현)은 web 쪽이다
    private static Set<JavaCodeUnit> workerSideApiUnits() {
        List<JavaCodeUnit> apiUnits = mainClasses.stream()
                .filter(RoleBoundaryTest::isApi)
                .flatMap(c -> c.getCodeUnits().stream())
                .toList();
        Set<JavaCodeUnit> workerSide = new HashSet<>();
        for (JavaCodeUnit u : apiUnits) {
            if (isWorkerAnnotated(u.getOwner())) workerSide.add(u);
        }
        assertThat(workerSide).as("worker 쪽 판정이 비었다 — 애너테이션 이름이 바뀌었는지 본다").isNotEmpty();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (JavaCodeUnit u : apiUnits) {
                if (workerSide.contains(u)) continue;
                Set<JavaCodeUnit> callers = new HashSet<>();
                for (JavaAccess<?> access : u.getAccessesToSelf()) {
                    if (!access.getOrigin().equals(u)) callers.add(access.getOrigin());
                }
                if (!callers.isEmpty() && callers.stream()
                        .allMatch(c -> workerSide.contains(c) || c.getOwner().getName().startsWith(ENGINE))) {
                    workerSide.add(u);
                    grew = true;
                }
            }
        }
        return workerSide;
    }

    // 중첩 클래스는 바깥 클래스의 애너테이션을 따른다
    private static boolean isWorkerAnnotated(JavaClass c) {
        for (JavaClass k = c; k != null; k = k.getEnclosingClass().orElse(null)) {
            if (k.isAnnotatedWith(EngineEndpoint.class) || k.isAnnotatedWith(ConditionalOnWorkerRole.class)) return true;
        }
        return false;
    }

    // 엔진 domain 패키지 — 외부 레이어를 모르는 순수 모델이라 web이 써도 쓰기·브로커 호출이 생기지 않는다
    private static boolean isDomain(JavaClass c) {
        String pkg = c.getPackageName() + ".";
        return pkg.contains(".domain.");
    }

    private static boolean isApi(JavaClass c) {
        return c.getName().startsWith(API);
    }
}
