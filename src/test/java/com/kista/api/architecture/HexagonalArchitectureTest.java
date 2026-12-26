package com.kista.api.architecture;



import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import jakarta.persistence.GeneratedValue;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetTime;
import java.time.OffsetDateTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameEndingWith;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Hexagonal Architecture 규칙")
class HexagonalArchitectureTest {

    private static JavaClasses classes;
    private static JavaClasses mainClasses;

    // 벤더 전용 도메인 모델 패키지 — broker 어댑터만 안다
    private static final String[] VENDOR_MODEL_PACKAGES = {
            "com.kista.tradingcore.broker.domain.model.toss..",
            "com.kista.tradingcore.broker.domain.model.meritz.."};
    // Entity 판정: JPA 애너테이션 또는 *Entity 이름
    private static final DescribedPredicate<JavaClass> IS_ENTITY =
            simpleNameEndingWith("Entity").or(annotatedWith(jakarta.persistence.Entity.class))
                    .or(annotatedWith(jakarta.persistence.Embeddable.class)).or(annotatedWith(jakarta.persistence.MappedSuperclass.class)).as("Entity");
    // application·domain이 몰라야 하는 인프라 타입
    private static final DescribedPredicate<JavaClass> INFRASTRUCTURE_TYPES =
            resideInAnyPackage("jakarta.persistence..", "org.springframework.data.jpa..", "org.springframework.data.redis..", "org.springframework.web.client..")
                    .or(resideInAnyPackage(VENDOR_MODEL_PACKAGES))
                    .or(IS_ENTITY).or(simpleNameEndingWith("JpaRepository")).as("인프라 타입");
    // 제거 대기 목록(single-impl-interfaces.txt)의 상한 — 목록에 새 항목을 더해 통과시키는 것을 막는다
    private static final int PENDING_REMOVAL_CEILING = 0;
    // 같은 모듈 구현이지만 유지하는 단일 구현 포트(이름 → 사유, decisions.md에 같은 이유를 적는다)
    private static final Map<String, String> KEPT_SINGLE_IMPL_PORTS = Map.ofEntries(
            Map.entry("com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort",
                    "모듈 밖에 adapter/out 구현(MarketCalendarStore)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.tradingcore.trading.application.port.output.OrderPort",
                    "stats·ops가 읽는 메서드만 공개 — 구현(OrderStore)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.tradingcore.trading.application.port.output.StrategyCyclePort",
                    "stats·ops가 읽는 메서드만 공개 — 구현(StrategyCycleStore)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.tradingcore.trading.application.port.output.StrategyPort",
                    "stats·ops가 읽는 메서드만 공개 — 구현(StrategyStore)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.tradingcore.trading.application.port.output.CyclePositionPort",
                    "stats·ops가 읽는 메서드만 공개 — 구현(CyclePositionStore)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.api.user.application.port.output.UserPort",
                    "finance·notify·ops가 주입 — 구현(UserPersistenceAdapter)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.api.user.application.port.output.UserSettingsPort",
                    "notify가 주입 — 구현(UserSettingsPersistenceAdapter)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.api.user.application.port.output.AdminNotificationSettingsPort",
                    "notify가 주입 — 구현(AdminNotificationSettingsPersistenceAdapter)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.api.user.application.port.output.UserSummaryPort",
                    "finance·ops가 주입 — 구현(UserSummaryAdapter)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.tradingcore.account.application.port.output.AccountPort",
                    "trading·stats·ops가 주입 — 구현(AccountPersistenceAdapter)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.tradingcore.broker.application.port.output.AccountTokenEvictionPort",
                    "account가 주입 — 구현(BrokerTokenStore)을 노출하지 않기 위해 유지"),
            Map.entry("com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort",
                    "trading·stats·ops가 주입 — 구현(PrivacyTradePersistenceAdapter)을 노출하지 않기 위해 유지"));

    @BeforeAll
    static void setUp() {
        classes = new ClassFileImporter().importPackages("com.kista");
        // classes는 tradingcore·shared 테스트까지 포함한다 — 테스트 코드는 도메인·벤더 타입을 정당하게 쓰므로
        // 운영 구조 규칙(contract·platform 의존, Account 애그리게이트, 인프라 타입)은 mainClasses로 검사한다
        mainClasses = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("com.kista");
    }

    @Test
    @DisplayName("JPA PK는 @GeneratedValue 대신 @UuidGenerator(VERSION_7)로 생성한다")
    void entity_ids_must_use_uuid_v7_generator() {
        // GenerationType.UUID는 Hibernate 기본이 랜덤 v4라 인덱스 끝에 붙지 않는다 — 시간순 v7로 통일
        ArchRule rule = noFields()
                .should().beAnnotatedWith(GeneratedValue.class)
                .because("UUID PK는 @UuidGenerator(style = UuidGenerator.Style.VERSION_7)로 생성한다");
        rule.check(classes);
    }

    @Test
    @DisplayName("shared.kernel은 다른 com.kista 모듈에 의존하지 않는다 — 전역 공용 어휘 불변식")
    void kernel_must_not_depend_on_other_modules() {
        // shared.kernel은 outbound reference 0인 순수 값 타입만 담는다는 전제로 OPEN 선언됨 —
        // 이 패키지가 다른 모듈을 참조하는 순간 여러 모듈이 공유하는 어휘로서의 전제가 깨진다.
        // 그동안 package-info 주석에만 있던 불변식을 실제로 강제한다.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista.shared.kernel..")
                .should().dependOnClassesThat(
                        resideInAPackage("com.kista..")
                                .and(resideOutsideOfPackage("com.kista.shared.kernel..")));
        rule.check(classes);
    }

    @Test
    @DisplayName("contract는 shared.kernel 외 다른 com.kista 모듈에 의존하지 않는다 — Published Language 불변식")
    void contract_must_not_depend_on_other_modules() {
        // contract는 프로세스 경계를 넘는 wire 스키마(순수 record)만 담는다 — 도메인 타입을 import하는 순간
        // tradingcore가 api를(또는 그 반대를) 컴파일 타임에 알게 된다. shared.kernel(공용 어휘) 참조만 허용하고,
        // 자기 자신(com.kista.shared.contract..)과 JDK·Jackson·Swagger·Bean Validation 어노테이션 외 의존은
        // contract_must_only_depend_on_allowed_packages가 별도로 잠근다.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista.shared.contract..")
                .should().dependOnClassesThat(
                        resideInAPackage("com.kista..")
                                .and(resideOutsideOfPackage("com.kista.shared.contract.."))
                                .and(resideOutsideOfPackage("com.kista.shared.kernel..")));
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("contract는 JDK·shared.kernel·Jackson/Swagger/Bean Validation 어노테이션 외에 의존하지 않는다")
    void contract_must_only_depend_on_allowed_packages() {
        // wire 스키마가 프레임워크·도메인 타입에 물들지 않게 허용 패키지 화이트리스트로 잠근다
        classes().that().resideInAPackage("com.kista.shared.contract..")
                .should().onlyDependOnClassesThat().resideInAnyPackage(
                        "java..", "com.kista.shared.contract..", "com.kista.shared.kernel..",
                        "com.fasterxml.jackson..", "tools.jackson..", "io.swagger..", "jakarta.validation..", "org.jspecify..",
                        "org.springframework.modulith..") // package-info의 @ApplicationModule 선언
                .check(mainClasses);
    }

    @Test
    @DisplayName("platform은 다른 com.kista 모듈에 의존하지 않는다 — 인프라 leaf 불변식")
    void platform_must_not_depend_on_other_modules() {
        // platform은 persistence base·crypto·스케쥴러 골격 등 순수 인프라만 담는다는 전제로 OPEN 선언됨 —
        // 이 패키지가 다른 애그리게이트 모듈을 참조하는 순간 인프라 leaf 전제가 깨진다 (shared.kernel과 동일 강제).
        // com.kista.common 소멸(모듈 경계 재구성 #3)로 예외 절도 함께 제거 — 이제 shared.kernel과 완전히 동일한 outbound-zero.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista.shared.platform..")
                .should().dependOnClassesThat(
                        resideInAPackage("com.kista..")
                                .and(resideOutsideOfPackage("com.kista.shared.platform..")));
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("UsTradeDates는 3개 Toss/Meritz/캘린더 어댑터에서만 사용한다 — 시간 기준 정책 allowlist 강제")
    void usTradeDates_must_only_be_used_by_allowlisted_adapters() {
        // constraints.md "시간 기준 정책"의 UsTradeDates 허용 규칙을 강제 — 허용 클래스 목록은 이 테스트가 SSOT, US 거래일 변환은 이 3개 클래스 내부
        // 전용, 도메인·서비스·orders persistence에서 사용 금지. 클래스 단위 allowlist(메서드 단위 아님) —
        // ClassFileImporter가 테스트 클래스도 import하므로(DoNotIncludeTests 미지정),
        // 향후 어댑터 테스트가 기대값 계산에 UsTradeDates를 직접 쓰면 이 규칙이 함께 걸린다 —
        // 그때는 allowlist에 추가할지 검토할 것.
        ArchRule rule = noClasses()
                .that().doNotHaveFullyQualifiedName("com.kista.tradingcore.calendar.domain.model.UsTradeDates")
                .and().doNotHaveFullyQualifiedName("com.kista.tradingcore.broker.adapter.out.toss.TossOrderApi")
                .and().doNotHaveFullyQualifiedName("com.kista.tradingcore.broker.adapter.out.meritz.MeritzTradingApi")
                .and().doNotHaveFullyQualifiedName("com.kista.tradingcore.calendar.adapter.out.persistence.MarketCalendarStore")
                .should().dependOnClassesThat()
                .haveFullyQualifiedName("com.kista.tradingcore.calendar.domain.model.UsTradeDates");
        rule.check(classes);
    }

    @Test
    @DisplayName("ZoneId.of는 TimeZones에서만 호출한다 — 시간대 상수 SSOT")
    void zoneId_of_must_only_be_called_in_TimeZones() {
        // 인라인 ZoneId.of("America/New_York") 4벌 재발 방지(CQ-01). main 클래스만 대상 — 테스트는 동적 zone 파싱이 있어 제외
        ArchRule rule = noClasses()
                .that().doNotHaveFullyQualifiedName("com.kista.shared.platform.time.TimeZones")
                .should().callMethod(ZoneId.class, "of", String.class);
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("main 코드는 시스템 시계를 직접 읽지 않는다 — Clock 빈 주입")
    void main_code_must_not_read_system_clock_directly() {
        // CQ-17: 정적 now()/Clock.system*() 금지, app 모듈 ClockConfig 1곳만 예외. now(Clock)은 허용
        // 메서드 호출과 메서드 참조(Instant::now 등)를 모두 검사한다
        Set<String> nowTypes = Set.of(LocalDate.class, LocalDateTime.class, LocalTime.class, Instant.class,
                ZonedDateTime.class, OffsetDateTime.class, YearMonth.class, Year.class, MonthDay.class, OffsetTime.class)
                .stream().map(Class::getName).collect(java.util.stream.Collectors.toSet());
        DescribedPredicate<JavaAccess<?>> systemClockAccess = new DescribedPredicate<>("system clock access") {
            @Override
            public boolean test(JavaAccess<?> a) {
                String owner = a.getTargetOwner().getName();
                String name = a.getName();
                boolean noArg = ((JavaCodeUnitAccess<?>) a).getTarget().getRawParameterTypes().isEmpty();
                boolean zoneArg = ((JavaCodeUnitAccess<?>) a).getTarget().getRawParameterTypes().size() == 1
                        && ((JavaCodeUnitAccess<?>) a).getTarget().getRawParameterTypes().get(0).isEquivalentTo(ZoneId.class);
                if (nowTypes.contains(owner)) {
                    return name.equals("now") && (noArg || zoneArg);
                }
                if (owner.equals(Clock.class.getName())) {
                    return (name.equals("systemUTC") || name.equals("systemDefaultZone")) && noArg
                            || name.equals("system") && zoneArg;
                }
                return false;
            }
        };
        ArchCondition<JavaClass> readsSystemClock = new ArchCondition<>("read the system clock directly") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                Stream.concat(javaClass.getMethodCallsFromSelf().stream(), javaClass.getMethodReferencesFromSelf().stream())
                        .filter(systemClockAccess)
                        .forEach(a -> events.add(SimpleConditionEvent.satisfied(javaClass, a.getDescription())));
            }
        };
        ArchRule rule = noClasses()
                .that().doNotHaveFullyQualifiedName("com.kista.api.app.ClockConfig")
                .should(readsSystemClock);
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("application.service는 TradingErrorReporter를 직접 쓰지 않는다 — 관리자 알림은 TradingErrorEvent 발행")
    void application_services_must_not_use_TradingErrorReporter() {
        // TradingErrorReporter는 adapter.in(스케쥴러·스트림 컨슈머)이 application.event를 직접 참조하지 않게 둔 우회 경로다(CQ-02). 자기 자신만 예외
        ArchRule rule = noClasses()
                .that().resideInAPackage("..application.service..")
                .and().doNotHaveSimpleName("TradingErrorReporter")
                .should().dependOnClassesThat().haveSimpleName("TradingErrorReporter");
        rule.check(classes);
    }

    @Test
    @DisplayName("matching 커널은 shared.kernel 외 다른 com.kista 모듈에 의존하지 않는다")
    void matching_must_not_depend_on_other_modules() {
        // matching은 주문생성 순수 계산 커널만 담는다 — outbound는 shared.kernel(공용 어휘)뿐이다.
        // PRIVACY 기준 매매표는 커널 소유 PrivacyPlan으로 받고, 변환은 privacy(PrivacyTradeBase.toPlan())가 맡는다.
        // 허용 목록 방식이라 신규 모듈(contract/stats/notify 등)이 생겨도 자동으로 차단된다.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista.tradingcore.matching..")
                .should().dependOnClassesThat(
                        resideInAPackage("com.kista..")
                                .and(resideOutsideOfPackage("com.kista.tradingcore.matching.."))
                                .and(resideOutsideOfPackage("com.kista.shared.kernel..")));
        rule.check(classes);
    }

    @Test
    @DisplayName("인바운드 어댑터(adapter.in·web)는 org.springframework.web.client(RestClient 등)에 의존하지 않는다")
    void inbound_adapters_must_not_perform_outbound_http() {
        // 컨트롤러가 직접 다른 프로세스를 호출하면 포트 없이 아웃바운드 I/O를 하게 되고, 호출 대상 장애가
        // 공개 엔드포인트 장애로 전파된다 — 외부 호출은 adapter.out의 *HttpAdapter(포트 구현)만 맡는다.
        ArchRule rule = noClasses()
                .that().resideInAnyPackage("com.kista..adapter.in..", "com.kista.api.app..")
                .should().dependOnClassesThat().resideInAPackage("org.springframework.web.client..");
        rule.check(classes);
    }

    @Test
    @DisplayName("notify는 순수 아웃바운드 게이트웨이 — 다른 모듈 서비스와 web.client(RestClient)에 의존하지 않는다")
    void notify_must_stay_pure_outbound_gateway() {
        // 텔레그램 봇 명령 채널(승인/거절·조회)은 지웠다(2026-12-19, 승인·거절은 관리자 웹 화면만). notify가 다른 모듈 서비스를 호출하거나
        // 다른 프로세스를 HTTP로 조회하는 순간 알림 게이트웨이가 다시 인바운드 명령 채널이 된다 —
        // 사용자 조회는 UserPort·이벤트로, 텔레그램 전송·getMe는 platform.telegram.TelegramHttpClient가 맡는다.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista.api.notify..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.kista..application.service..", "org.springframework.web.client..");
        rule.check(classes);
    }

    @Test
    @DisplayName("broker 밖에서는 벤더 전용 도메인 모델(domain.model.toss/meritz)을 참조하지 않는다 — 벤더 타입 침투 차단")
    void vendor_models_must_not_leak_outside_broker() {
        // Toss 전용 타입(TossApiException/TossHoldingsApi 응답 등)은 broker 어댑터 전용이다 — 소비자는 벤더 중립 타입
        // (BrokerApiException/BrokerCandle 등)만 안다. 신규 브로커 추가가 "구현체 1개 추가"로 끝나도록 잠근다.
        ArchRule rule = noClasses()
                .that().resideOutsideOfPackage("com.kista.tradingcore.broker..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(VENDOR_MODEL_PACKAGES);
        rule.check(classes);
    }

    @Test
    @DisplayName("app(앱셸)은 순수 inbound sink — application.service/adapter.out에 의존하지 않는다")
    void web_must_stay_pure_inbound_sink() {
        // com.kista.api.app은 패키지에 adapter/application/domain 세그먼트가 없어
        // 위 도메인/application.service 규칙 와일드카드에 안 걸린다(미검사 표면) — 이 규칙으로 직접 강제한다.
        // 예외: RuntimeConfigService — 메타 번들(MetaController)이 RuntimeConfigService와 같은 경로로
        // 런타임 값을 읽도록 ops가 NamedInterface("api")로 공개한 읽기 전용 조회 한 개(값 복제 방지)
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista.api.app..")
                .should().dependOnClassesThat(
                        JavaClass.Predicates.resideInAnyPackage("com.kista..application.service..", "com.kista..adapter.out..")
                                .and(DescribedPredicate.not(JavaClass.Predicates.equivalentTo(
                                        com.kista.api.ops.application.service.RuntimeConfigService.class)))
                );
        // 앱셸 규칙은 운영 코드만 본다 — 테스트(IT)는 픽스처로 서비스를 직접 쓴다
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("@Aspect는 저장소에 두지 않는다 — 포인트컷 문자열은 모듈 간 숨은 런타임 결합을 만든다")
    void no_aspects_in_codebase() {
        // 포인트컷 문자열은 Modulith(ApplicationModules.verify)·ArchUnit이 보지 못하는 모듈 간 런타임 결합을 만든다
        // (옛 admin ErrorLogAspect가 notify의 notifyError를 문자열로 가로채던 사례) — 횡단 관심사는 이벤트 발행으로 푼다.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista..")
                .should().beAnnotatedWith("org.aspectj.lang.annotation.Aspect");
        rule.check(classes);
    }

    @Test
    @DisplayName("trading application.service·BatchContext는 Account 애그리게이트를 들고 다니지 않는다 — TradingAccount 투영만 사용")
    void trading_batch_path_must_not_carry_account_aggregate() {
        // BatchContext가 복호화된 자격증명을 담은 Account 전체를 들고 배치·프리뷰·리포트 경로를 흘러다니던 결합(리뷰 F8)을 잠근다.
        // 이 경로는 id/userId/nickname/brokerRef 4필드만 쓰므로 trading 소유 투영 TradingAccount만 받는다.
        // TradingAccount.from()은 정의 1곳이며 호출 경계는 2곳(BatchContextFactory / TradingPreviewService)이다.
        // 타입 표면을 좁히는 것이지 자격증명 은닉이 아니다 — brokerRef는 여전히 자격증명을 담고 toString만 마스킹한다.
        // 대상은 application.service 전체 + BatchContext(denylist 방식 — 신규·개명 클래스가 조용히 검사에서 빠지지 않는다).
        // BatchContextFactory는 adapter.in.schedule이라 대상 밖이다.
        // 아래 제외 목록은 Account를 실제로 참조하는 소유권 검증·계좌 조회 경로 클래스만 남긴다(실측으로 확인).
        // TradingPreviewService는 requireOwnedAccount 결과를 곧바로 TradingAccount.from()에 넘겨
        // Account 타입을 선언·보관하지 않으므로 제외 대상이 아니다 — 나중에 Account를 직접 다루게 되면 이 규칙이 잡는다.
        Set<String> accountAllowed = Set.of(
                "com.kista.tradingcore.trading.application.service.support.SelectionChain",      // 소유권 검증(verifyOwnedBy)
                "com.kista.tradingcore.trading.application.service.OrderCancelService",           // 소유권 검증
                "com.kista.tradingcore.trading.application.service.VrReconfigureService",        // 소유권 검증
                "com.kista.tradingcore.trading.application.service.StrategyCreationService",     // 계좌 소유권·브로커 검증
                "com.kista.tradingcore.trading.application.service.StrategyService",             // 계좌 소유권 검증
                "com.kista.tradingcore.trading.application.service.StrategyUpdateWriter",        // StrategyService.update 쓰기 분리분 — 소유권 검증 + 계좌 통화(응답 조립)
                "com.kista.tradingcore.trading.application.service.CapitalAdjustmentService",    // 추가·인출 진입점 — 소유권 검증 + 최소 시드용 브로커 참조
                "com.kista.tradingcore.trading.application.service.support.StrategyHistoryQueryService", // 소유권 검증
                "com.kista.tradingcore.trading.application.service.ManualTradeCorrectionService", // 소유권 검증
                "com.kista.tradingcore.trading.application.service.AccountOpenOrderCanceller",   // 계좌 삭제 전 미체결 주문 취소(account 정의 포트가 Account를 넘김)
                "com.kista.tradingcore.trading.application.service.UserTradingDataEraseService", // 탈퇴 미체결 취소(AccountService.listByUser → AccountOpenOrderCancelPort가 Account를 받음)
                "com.kista.tradingcore.trading.application.service.DcaConfigService",            // 소유권 검증 + 계좌 브로커 시장 규칙 검증
                "com.kista.tradingcore.trading.application.service.CapitalLedgerService",     // 소유권 검증 + 계좌 통화(금액 자릿수·문구)
                "com.kista.tradingcore.trading.application.service.AccountLedgerTotalsService",  // 소유권 검증 + 계좌 통화(반올림)
                "com.kista.tradingcore.trading.application.service.support.OwnedStrategy"       // 전략+소유 계좌 검증 결과 — 서비스가 계좌 통화·시장·브로커를 읽는 단일 통로
        );
        // 제외 목록 오타·개명 감지 — 이름이 실제 클래스로 존재해야 한다
        Set<String> existing = new java.util.HashSet<>();
        classes.forEach(c -> existing.add(c.getName()));
        assertThat(existing).containsAll(accountAllowed);
        // 중첩 클래스(TradingService$X 등)는 바깥 클래스 기준으로 제외 판정
        DescribedPredicate<JavaClass> isBatchPath = DescribedPredicate.describe(
                "trading 배치 경로 클래스(application.service 전체 + BatchContext, 제외 목록 제외)",
                c -> (c.getPackageName().startsWith("com.kista.tradingcore.trading.application.service")
                        || c.getName().equals("com.kista.tradingcore.trading.domain.model.BatchContext"))
                        && !accountAllowed.contains(c.getName().split("\\$")[0]));
        ArchRule rule = noClasses()
                .that(isBatchPath)
                .should().dependOnClassesThat().haveFullyQualifiedName("com.kista.tradingcore.account.domain.model.Account");
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("도메인은 어떤 외부 레이어도 의존하지 않는다")
    void domain_must_not_depend_on_outer_layers() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista..domain..")
                .should().dependOnClassesThat()
                .resideInAnyPackage(
                        "com.kista..application..",
                        "com.kista..adapter..",
                        "org.springframework.stereotype..",
                        "jakarta.persistence.."
                );
        rule.check(classes);
    }

    @Test
    @DisplayName("application 레이어는 인바운드 어댑터를 의존하지 않는다 — 아웃바운드 구현(Store·클라이언트)은 직접 써도 된다")
    void application_must_not_depend_on_inbound_adapters() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista..application..")
                .should().dependOnClassesThat()
                .resideInAPackage("com.kista..adapter.in..");
        rule.check(classes);
    }

    @Test
    @DisplayName("application·domain은 인프라 타입(JPA·Entity·JpaRepository·RestClient·벤더 모델)을 모른다")
    void application_and_domain_must_not_see_infrastructure_types() {
        // 헥사고날에서 지키려는 성질은 패키지가 아니라 타입이다 — 구현 클래스를 직접 써도 이 타입들만 새지 않으면 된다
        ArchRule rule = noClasses()
                .that().resideInAnyPackage("com.kista..application..", "com.kista..domain..")
                // 벤더 모델 패키지 자신은 domain 아래라 대상에서 뺀다
                .and().resideOutsideOfPackages(VENDOR_MODEL_PACKAGES)
                .should().dependOnClassesThat(INFRASTRUCTURE_TYPES);
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("영속 구현(*Store·*Adapter)의 public 메서드 시그니처에 Entity가 나오지 않는다")
    void stores_expose_domain_types_only() {
        // 서비스가 영속 구현을 직접 주입받아도 Entity가 application으로 새지 않게 시그니처를 잠근다(제네릭 인자 포함)
        ArchRule rule = methods()
                .that().arePublic()
                .and().areDeclaredInClassesThat().resideInAPackage("com.kista..adapter.out.persistence..")
                .and().areDeclaredInClassesThat(simpleNameEndingWith("Store").or(simpleNameEndingWith("Adapter")))
                .should(new ArchCondition<JavaMethod>("not expose Entity types in signature") {
                    @Override
                    public void check(JavaMethod method, ConditionEvents events) {
                        Stream.concat(Stream.of(method.getReturnType()), method.getParameterTypes().stream())
                                .flatMap(type -> type.getAllInvolvedRawTypes().stream())
                                .filter(IS_ENTITY)
                                .forEach(entity -> events.add(SimpleConditionEvent.violated(method,
                                        method.getFullName() + " 시그니처에 " + entity.getSimpleName())));
                    }
                });
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("최상위 인터페이스는 구현이 2개 이상이거나 다른 모듈이 구현하거나 허용 목록(유지·제거 대기)에 있어야 한다 — 거울 인터페이스 재발 방지")
    void interfaces_must_earn_their_keep() throws IOException {
        // 제거 대기 목록은 줄어들기만 한다 — 포트를 지우거나 구현이 늘면 목록에서도 빼야 통과한다(지침서 01 단계 C)
        Set<String> pendingRemoval;
        try (var in = getClass().getResourceAsStream("/architecture/single-impl-interfaces.txt")) {
            pendingRemoval = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .collect(Collectors.toSet());
        }
        // 프레임워크·람다가 구현을 만드는 타입과 sealed 값 타입은 구현 수를 세지 않는다(지침서 01의 9절 답)
        Set<String> singleImpl = mainClasses.stream()
                .filter(c -> c.isInterface() && c.isTopLevelClass() && !c.isAnnotation() && !c.getSimpleName().equals("package-info"))
                .filter(c -> !c.isAssignableTo(org.springframework.data.repository.Repository.class)
                        && !c.isAnnotatedWith(FunctionalInterface.class) && !c.reflect().isSealed())
                .filter(c -> {
                    List<JavaClass> impls = c.getAllSubclasses().stream().filter(sub -> !sub.isInterface()).toList();
                    // 유일한 구현이 다른 모듈에 있으면 순환을 끊는 포트 역전이다(decisions.md "포트 역전(DIP)")
                    return impls.isEmpty() || impls.size() == 1 && moduleOf(impls.getFirst()).equals(moduleOf(c));
                })
                .map(JavaClass::getName)
                .collect(Collectors.toSet());

        assertThat(KEPT_SINGLE_IMPL_PORTS.keySet()).as("유지 포트 목록의 포트가 존재한다").allMatch(mainClasses::contain);
        assertThat(singleImpl).as("구현이 하나뿐인 새 인터페이스 — 구체 클래스를 직접 쓴다")
                .allMatch(name -> KEPT_SINGLE_IMPL_PORTS.containsKey(name) || pendingRemoval.contains(name));
        assertThat(pendingRemoval).as("제거 대기 목록은 줄어들기만 한다 — 줄이면 PENDING_REMOVAL_CEILING도 내린다")
                .hasSizeLessThanOrEqualTo(PENDING_REMOVAL_CEILING);
        assertThat(pendingRemoval).as("제거 대기 목록에 남은 낡은 항목 — single-impl-interfaces.txt에서 지운다")
                .allMatch(name -> singleImpl.contains(name) && !KEPT_SINGLE_IMPL_PORTS.containsKey(name));
        // 유지 목록도 낡으면 지운다 — 구현이 늘거나 다른 모듈로 옮겨 간 포트가 남지 않게
        assertThat(KEPT_SINGLE_IMPL_PORTS.keySet()).as("유지 포트 목록에 남은 낡은 항목").allMatch(singleImpl::contains);
    }

    // com.kista.<루트>.<모듈> — Modulith 모듈과 같은 단위
    private static String moduleOf(JavaClass c) {
        return Arrays.stream(c.getPackageName().split("\\.")).limit(4).collect(Collectors.joining("."));
    }

    @Test
    @DisplayName("Service 클래스는 @Service 어노테이션을 가져야 한다")
    void service_classes_must_be_annotated_with_service() {
        ArchRule rule = classes()
                .that().resideInAPackage("com.kista..application.service..")
                .and().haveSimpleNameEndingWith("Service")
                .should().beAnnotatedWith(org.springframework.stereotype.Service.class);
        rule.check(classes);
    }

    @Test
    @DisplayName("아웃바운드 포트 인터페이스는 *Port 접미사를 가져야 한다")
    void outbound_port_interfaces_must_have_Port_suffix() {
        ArchRule rule = classes()
                .that().resideInAPackage("com.kista..application.port.output..")
                .and().areInterfaces()
                // package-info.class는 ACC_INTERFACE 플래그로 컴파일되어 areInterfaces()에 오탐 매칭됨 — 제외
                .and().doNotHaveSimpleName("package-info")
                .should().haveSimpleNameEndingWith("Port");
        rule.check(classes);
    }

    @Test
    @DisplayName("persistence JpaRepository는 *JpaRepository 접미사를 가져야 한다")
    void persistence_jpa_repositories_must_have_JpaRepository_suffix() {
        ArchRule rule = classes()
                .that().resideInAPackage("com.kista..adapter.out.persistence..")
                .and().areInterfaces()
                .and().areAssignableTo(org.springframework.data.jpa.repository.JpaRepository.class)
                .should().haveSimpleNameEndingWith("JpaRepository");
        rule.check(classes);
    }

    @Test
    @DisplayName("persistence JpaRepository는 package-private이어야 한다")
    void persistence_jpa_repositories_must_be_package_private() {
        ArchRule rule = classes()
                .that().resideInAPackage("com.kista..adapter.out.persistence..")
                .and().areInterfaces()
                .and().haveSimpleNameEndingWith("JpaRepository")
                .should().bePackagePrivate();
        rule.check(classes);
    }

    @Test
    @DisplayName("JPA Entity는 package-private이어야 한다 — 애그리게이트 Store 뒤에 숨는다")
    void persistence_entities_must_be_package_private() {
        // 지침서 02 2-3: Entity·JpaRepository는 Store 뒤 package-private, 밖으로는 도메인 타입·View만 나간다
        ArchRule rule = classes()
                .that().areAnnotatedWith(jakarta.persistence.Entity.class)
                .should().bePackagePrivate();
        rule.check(mainClasses);
    }

    @Test
    @DisplayName("application.service는 org.springframework.web에 의존하지 않는다")
    void application_service_must_not_depend_on_spring_web() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista..application.service..")
                .should().dependOnClassesThat()
                .resideInAPackage("org.springframework.web..");
        rule.check(classes);
    }

    @Test
    @DisplayName("application.service는 org.springframework.http.HttpStatus에 의존하지 않는다")
    void application_service_must_not_depend_on_http_status() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista..application.service..")
                .should().dependOnClassesThat()
                .haveFullyQualifiedName("org.springframework.http.HttpStatus");
        rule.check(classes);
    }

    @Test
    @DisplayName("SSE EmitterRegistry는 adapter.in (controller)에서만 주입된다 — application 직접 의존 금지")
    void sse_emitter_registry_must_not_be_used_in_application_layer() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.kista..application..")
                .should().dependOnClassesThat()
                .resideInAPackage("com.kista..adapter.out.sse..");
        rule.check(classes);
    }

    @Test
    @DisplayName("생성자가 2개 이상인 Spring 빈은 정확히 하나에 @Autowired가 있어야 한다")
    void multi_constructor_beans_must_have_exactly_one_autowired_constructor() {
        // 실 인시던트 재발 방지: TossRedisTokenStore가 생성자 2개(테스트용 Clock 주입 오버로드 포함)인데
        // @Autowired가 없어 Spring이 기본 생성자를 못 찾고 BeanCreationException으로 부팅 자체가 실패한 사례
        ArchRule rule = classes()
                .that().areAnnotatedWith(org.springframework.stereotype.Component.class)
                .or().areAnnotatedWith(org.springframework.stereotype.Service.class)
                .or().areAnnotatedWith(org.springframework.stereotype.Repository.class)
                .should(haveExactlyOneAutowiredConstructorWhenMultiple());
        rule.check(classes);
    }

    @Test
    @DisplayName("@Scheduled 메서드를 가진 클래스는 @ConditionalOnWorkerRole이 있어야 한다 — web role(kista-api)의 배치 중복 실행 방지")
    void scheduled_classes_must_be_gated_by_worker_role() {
        // adapter.in.redis는 스트림 복구용이라 web role에서도 돌아야 한다(단계 M9에서 삭제 대상), shared는 공용 인프라
        ArchRule rule = classes()
                .that(new DescribedPredicate<JavaClass>("@Scheduled 메서드를 가진 클래스") {
                    @Override
                    public boolean test(JavaClass c) {
                        return c.getMethods().stream().anyMatch(m -> m.isAnnotatedWith(org.springframework.scheduling.annotation.Scheduled.class));
                    }
                })
                .and().resideOutsideOfPackages(Stream.concat(Stream.of("..adapter.in.redis.."), Stream.of(ModuleGroups.tree(ModuleGroups.SHARED))).toArray(String[]::new))
                .should().beAnnotatedWith(com.kista.shared.platform.role.ConditionalOnWorkerRole.class);
        rule.check(mainClasses);
    }

    private static ArchCondition<JavaClass> haveExactlyOneAutowiredConstructorWhenMultiple() {
        return new ArchCondition<>("생성자가 2개 이상이면 정확히 하나에 @Autowired가 있어야 함") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                Set<JavaConstructor> constructors = javaClass.getConstructors();
                if (constructors.size() < 2) {
                    return;
                }
                long autowiredCount = constructors.stream()
                        .filter(constructor -> constructor.isAnnotatedWith(Autowired.class))
                        .count();
                if (autowiredCount != 1) {
                    events.add(SimpleConditionEvent.violated(javaClass, String.format(
                            "%s has %d constructors but %d are annotated with @Autowired (expected exactly 1)",
                            javaClass.getFullName(), constructors.size(), autowiredCount)));
                }
            }
        };
    }
}
