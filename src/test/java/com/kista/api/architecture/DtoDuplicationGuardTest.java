package com.kista.api.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

// 지침서 02 T9 — 같은 필드 record 사본(①)과 컨트롤러의 애그리게이트 반환(②)을 막는 재발 방지 가드
// Entity 반환은 HexagonalArchitectureTest.persistence_entities_must_be_package_private가 막으므로 여기서 보지 않는다
@DisplayName("DTO 사본 가드(지침서 02 T9)")
class DtoDuplicationGuardTest {

    // 모듈 = com.kista.<api|tradingcore|shared>.<모듈> — R7 뒤 이름(com.kista.<모듈>)에도 맞는다
    private static final Pattern MODULE = Pattern.compile("^com\\.kista\\.(?:(?:api|tradingcore|shared)\\.)?[^.]+");

    // 남겨 둔 같은 필드 record 쌍 — 키는 패키지를 뺀 이름(이름순 "A = B", 중첩은 Outer$Inner). 사본을 지우면 같은 커밋에서 여기서도 지운다
    private static final Set<String> ALLOWED_SAME_FIELD_PAIRS = Set.of(
            "AccountRequest = RegisterAccountCommand", // 요청 하나가 등록·수정 Command 둘로 갈라진다(지침서 02 T4)
            "AdminSettingsRequest$BenchmarkFieldRequest = BenchmarkFieldSettings", // 요청은 칸별 @NotNull 400 메시지, 도메인은 생성자 불변식(기본값 ∈ 허용 목록)
            "AssetSnapshotAggregates$CategoryAmount = FlowTrendPoint$RootAmount", // 스펙에 스키마 둘(CategoryAmount·FlowTrendRootAmount)로 나가 합치면 스펙이 바뀐다
            "BacktestPoint = EquityPoint", // 결과 record끼리 유지(decisions.md 중복 유지 — BacktestPoint는 프론트 차트 재사용)
            "CapitalInjectionRequest = InjectCapitalCommand", // 정리 후보 — 요청 검증(@Digits 포함)·설명만 더한다(지침서 02 T5가 T9 판단으로 넘김)
            "CapitalWithdrawalRequest = WithdrawCapitalCommand", // 정리 후보 — 요청 검증(@Digits 포함)·설명만 더한다(지침서 02 T5가 T9 판단으로 넘김)
            "ConsentRequirement = ConsentResponse", // 정리 후보 — 응답이 결과 record를 그대로 옮겨 담는다(스펙에는 ConsentResponse만 나간다)
            "CredentialsRequest = UpdateCredentialsCommand", // 요청이 strip()으로 다듬는다(지침서 02 T4)
            "DcaConditionRequest = DcaConditionResponse", // 요청은 모두 nullable(검증은 DcaCondition), 응답은 indicator·operator가 required라 합치면 스펙이 바뀐다
            "DcaRuleResponse$Sizing = DcaSizingRequest", // 스펙에 스키마 둘(Sizing·DcaSizingRequest)로 나가고 요청만 @NotNull·설명을 단다
            "FidaPlannedOrder = PrivacyOrderAddCommand", // FIDA 수신 외부 계약(decisions.md narrowing projection)과 관리자 입력(생성자 검증)
            "FinanceAccountCommand = FinanceAccountRequest", // 요청이 빈 문자열을 null로 정규화한다(지침서 02 T3)
            "FinanceCategoryCommand = FinanceCategoryRequest", // 길이 검증이 다듬기 전 값을 봐야 한다(지침서 02 T3)
            "OwnedStrategy = SelectionChain$Selection", // 정리 후보 — 서비스 내부 결과라 스펙과 무관하고, 검증(사용자 소유권·관리자 선택 체인)만 다르다
            "RefreshResponse = TokenResponse", // 스키마 이름이 달라 합치면 스펙이 바뀐다(지침서 02 T4)
            "SplitGuard$AppliedOverride = SplitPriceCheck$NotAdjustedYet"); // 판정 결과(sealed Verdict)와 걸어 둔 보정 상태(isFor 판정)로 역할이 다르다

    // 컨트롤러가 그대로 돌려주면 안 되는 애그리게이트(단순 이름) — 결과 record·View를 쓴다(CLAUDE.md RESTful 설계 원칙)
    private static final Set<String> AGGREGATES = Set.of("Strategy", "StrategyCycle", "StrategyVersion", "CyclePosition", "Order", "Account", "User");

    private static JavaClasses mainClasses; // main 클래스 전체(테스트 제외)

    @BeforeAll
    static void setUp() {
        mainClasses = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("com.kista");
    }

    @Test
    @DisplayName("같은 모듈 안 컴포넌트 이름·타입 집합이 같은 record 쌍은 허용 목록과 정확히 같다")
    void same_field_record_pairs_must_match_allow_list() {
        // 컴포넌트 1개 이하(모양이 우연히 겹친다)와 이벤트(같은 payload, 다른 의미)는 대상이 아니다
        List<Class<?>> records = mainClasses.stream()
                .filter(JavaClass::isRecord)
                .map(JavaClass::reflect)
                .filter(c -> c.getRecordComponents().length >= 2 && !c.getSimpleName().endsWith("Event"))
                .toList();
        Map<String, List<String>> pairsByKey = new TreeMap<>();
        for (int i = 0; i < records.size(); i++) {
            for (int j = i + 1; j < records.size(); j++) {
                Class<?> a = records.get(i);
                Class<?> b = records.get(j);
                if (module(a).equals(module(b)) && components(a).equals(components(b))) {
                    pairsByKey.computeIfAbsent(pairKey(a, b), k -> new ArrayList<>()).add(a.getName() + " = " + b.getName());
                }
            }
        }
        // 키가 패키지를 빼므로 같은 이름 record가 한 모듈의 다른 패키지에 생기면 허용 키 뒤에 숨을 수 있다 — 키 하나에 쌍 하나
        assertThat(pairsByKey.entrySet().stream().filter(e -> e.getValue().size() > 1).map(Object::toString).toList())
                .as("패키지를 뺀 이름이 같은 쌍이 여럿 — 한쪽 이름을 바꾼다").isEmpty();
        Set<String> found = pairsByKey.keySet();

        // 늘어난 쌍은 새 사본, 사라진 쌍은 지운 사본 — 어느 쪽이든 목록과 코드를 같은 커밋에서 맞춘다
        Set<String> added = new TreeSet<>(found);
        added.removeAll(ALLOWED_SAME_FIELD_PAIRS);
        Set<String> removed = new TreeSet<>(ALLOWED_SAME_FIELD_PAIRS);
        removed.removeAll(found);
        assertThat(added).as("새 같은 필드 record 사본 — 사본을 지우고 남은 타입을 쓴다").isEmpty();
        assertThat(removed).as("허용 목록에만 남은 쌍 — 사본이 사라졌으면 목록에서 지운다").isEmpty();
    }

    @Test
    @DisplayName("컨트롤러는 애그리게이트(Strategy·StrategyCycle·StrategyVersion·CyclePosition·Order·Account·User)를 반환하지 않는다")
    void controllers_must_not_return_aggregates() {
        // 애그리게이트가 개명·이동되면 규칙이 조용히 비지 않게 이름마다 main 클래스가 있는지 먼저 본다
        Set<Class<?>> aggregates = mainClasses.stream()
                .filter(c -> c.isTopLevelClass() && AGGREGATES.contains(c.getSimpleName()))
                .map(JavaClass::reflect)
                .collect(Collectors.toSet());
        assertThat(aggregates.stream().map(Class::getSimpleName).collect(Collectors.toSet()))
                .as("애그리게이트 이름 목록과 main 클래스가 어긋난다 — 개명됐으면 AGGREGATES를 고친다")
                .containsExactlyInAnyOrderElementsOf(AGGREGATES);

        // 반환 타입과 그 제네릭 인자(ResponseEntity·List·Items·CursorPage 등)만 본다 — 응답 record의 필드는 보지 않는다
        List<String> violations = new ArrayList<>();
        for (JavaClass controller : mainClasses) {
            if (!controller.isAnnotatedWith(RestController.class) && !controller.isAnnotatedWith(Controller.class)) continue;
            for (Method m : controller.reflect().getDeclaredMethods()) {
                if (!Modifier.isPublic(m.getModifiers()) || m.isSynthetic()) continue;
                Set<Class<?>> returned = new TreeSet<>((x, y) -> x.getName().compareTo(y.getName()));
                collectTypes(m.getGenericReturnType(), returned);
                returned.stream().filter(aggregates::contains)
                        .forEach(c -> violations.add(controller.getSimpleName() + "." + m.getName() + " → " + c.getSimpleName()));
            }
        }
        assertThat(violations).as("컨트롤러가 애그리게이트를 반환한다 — 결과 record나 View를 돌려준다").isEmpty();
    }

    // 타입과 그 안의 제네릭 인자·배열 원소·와일드카드 상한에 나오는 클래스를 모두 모은다
    private static void collectTypes(Type type, Set<Class<?>> out) {
        switch (type) {
            case ParameterizedType p -> {
                collectTypes(p.getRawType(), out);
                for (Type arg : p.getActualTypeArguments()) collectTypes(arg, out);
            }
            case GenericArrayType g -> collectTypes(g.getGenericComponentType(), out);
            case WildcardType w -> Arrays.stream(w.getUpperBounds()).forEach(u -> collectTypes(u, out));
            case Class<?> c when c.isArray() -> collectTypes(c.getComponentType(), out);
            case Class<?> c -> out.add(c);
            default -> { }
        }
    }

    // 패키지에서 모듈 부분만 — 정규식에 맞지 않으면 패키지 전체
    private static String module(Class<?> c) {
        Matcher m = MODULE.matcher(c.getPackageName());
        return m.find() ? m.group() : c.getPackageName();
    }

    // 패키지를 뺀 이름 둘을 이름순으로 — R7이 패키지를 바꿔도 키가 그대로다
    private static String pairKey(Class<?> a, Class<?> b) {
        String x = localName(a);
        String y = localName(b);
        return x.compareTo(y) <= 0 ? x + " = " + y : y + " = " + x;
    }

    // 패키지를 뺀 클래스 이름(중첩은 Outer$Inner)
    private static String localName(Class<?> c) {
        return c.getName().substring(c.getPackageName().length() + 1);
    }

    // record 컴포넌트를 "이름:제네릭 타입" 집합으로 — 순서는 보지 않는다
    private static Set<String> components(Class<?> c) {
        return Arrays.stream(c.getRecordComponents())
                .map(rc -> rc.getName() + ":" + rc.getGenericType().getTypeName())
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
