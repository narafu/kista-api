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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

// 지침서 02 T9 — 타입은 한 번만 선언한다(2-1 View record 하나)는 규칙의 재발 방지 가드
@DisplayName("DTO 사본 가드(지침서 02 T9)")
class DtoDuplicationGuardTest {

    // 모듈별로 남은 같은 필드 record 쌍의 수 — 02 T3·T4·T5·T7이 사본을 지우면 같은 커밋에서 내린다(올리지 않는다)
    private static final Map<String, Integer> SAME_FIELD_PAIR_CEILING = Map.of(
            "com.kista.api.finance", 21,          // 02 T3 대기: Request↔Command, Response↔도메인 집계 사본
            "com.kista.tradingcore.trading", 15,  // 02 T5 남은 것: 미리보기·검증·자본 입출금 Request·Response 사본
            "com.kista.tradingcore.stats", 9,     // 02 T7 대기: 백테스트·자산 곡선 Response↔도메인 사본
            "com.kista.api.ops", 7,               // 02 T4(admin, 05와 조율) 대기: 관리자 Response↔도메인 사본
            "com.kista.tradingcore.account", 3,   // 02 T4 대기: AccountRequest·CredentialsRequest↔Command 사본
            "com.kista.api.benchmark", 2,         // 02 T4 대기: 비교 응답 Point·Summary↔도메인 사본
            "com.kista.api.user", 1,              // TokenResponse·RefreshResponse — 스키마 이름이 달라 합치면 스펙이 바뀐다
            "com.kista.tradingcore.privacy", 1);  // 02 T7 대기: PrivacyOrderAddCommand↔FidaPlannedOrder

    private static JavaClasses mainClasses;

    @BeforeAll
    static void setUp() {
        mainClasses = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("com.kista");
    }

    @Test
    @DisplayName("같은 모듈 안에 컴포넌트 이름·타입 집합이 같은 record를 새로 만들지 않는다")
    void same_module_records_must_not_share_identical_components() {
        // 컴포넌트 1개 이하(모양이 우연히 겹친다)와 이벤트(같은 payload, 다른 의미)는 대상이 아니다
        List<Class<?>> records = mainClasses.stream()
                .filter(JavaClass::isRecord)
                .map(JavaClass::reflect)
                .filter(c -> c.getRecordComponents().length >= 2 && !c.getSimpleName().endsWith("Event"))
                .toList();
        Map<String, List<String>> pairsByModule = new TreeMap<>();
        for (int i = 0; i < records.size(); i++) {
            for (int j = i + 1; j < records.size(); j++) {
                Class<?> a = records.get(i);
                Class<?> b = records.get(j);
                if (module(a).equals(module(b)) && components(a).equals(components(b))) {
                    pairsByModule.computeIfAbsent(module(a), k -> new ArrayList<>()).add(a.getName() + " = " + b.getName());
                }
            }
        }
        // 상한과 정확히 같아야 한다: 넘으면 새 사본, 모자라면 사본을 지운 것이니 상한을 내린다(내린 값이 다음 상한)
        Set<String> modules = new TreeSet<>(SAME_FIELD_PAIR_CEILING.keySet());
        modules.addAll(pairsByModule.keySet());
        List<String> mismatched = new ArrayList<>();
        for (String module : modules) {
            List<String> pairs = pairsByModule.getOrDefault(module, List.of());
            int ceiling = SAME_FIELD_PAIR_CEILING.getOrDefault(module, 0);
            if (pairs.size() != ceiling) {
                mismatched.add(module + " " + pairs.size() + "쌍(상한 " + ceiling + "): " + pairs);
            }
        }
        assertThat(mismatched).as("같은 필드 record 사본 — 늘었으면 하나를 지우고 남은 타입을 쓴다(View·Command 직접 바인딩), 줄었으면 상한을 내린다").isEmpty();
    }

    @Test
    @DisplayName("컨트롤러는 JPA Entity·도메인 애그리게이트를 반환하지 않는다 — 응답 DTO·View만")
    void controllers_must_not_return_entities_or_domain_aggregates() {
        // 반환 타입과 제네릭 인자(ResponseEntity·Items·CursorPage·Map)는 도메인 타입이면 안 된다(enum·*View는 허용, 2-1).
        // 응답 record의 컴포넌트는 Entity만 막는다 — 도메인 값 record(VrSummary 등)를 품는 것은 사본을 줄이는 방향이라 허용
        List<String> violations = new ArrayList<>();
        for (JavaClass controller : mainClasses) {
            if (!controller.isAnnotatedWith(RestController.class) && !controller.isAnnotatedWith(Controller.class)) continue;
            for (Method m : controller.reflect().getDeclaredMethods()) {
                if (!Modifier.isPublic(m.getModifiers()) || m.isSynthetic()) continue;
                collectLeaks(m.getGenericReturnType(), true, controller.getSimpleName() + "." + m.getName(), new HashSet<>(), violations);
            }
        }
        assertThat(violations).as("컨트롤러 응답에 Entity·도메인 타입 — 응답 DTO나 *View record로 바꾼다").isEmpty();
    }

    private static void collectLeaks(Type type, boolean returned, String path, Set<Type> seen, List<String> violations) {
        if (!returned && !seen.add(type)) return; // 반환 위치는 컴포넌트로 먼저 본 타입이어도 다시 검사한다
        switch (type) {
            case ParameterizedType p -> {
                collectLeaks(p.getRawType(), returned, path, seen, violations);
                for (Type arg : p.getActualTypeArguments()) collectLeaks(arg, returned, path, seen, violations);
            }
            case GenericArrayType g -> collectLeaks(g.getGenericComponentType(), returned, path, seen, violations);
            case WildcardType w -> Arrays.stream(w.getUpperBounds()).forEach(u -> collectLeaks(u, returned, path, seen, violations));
            case Class<?> c when c.isArray() -> collectLeaks(c.getComponentType(), returned, path, seen, violations);
            case Class<?> c when c.getName().startsWith("com.kista.") && !c.isEnum() -> {
                if (isEntity(c) || (returned && isDomainType(c))) violations.add(path + " → " + c.getName());
                if (c.isRecord()) {
                    for (var rc : c.getRecordComponents()) collectLeaks(rc.getGenericType(), false, path + "." + rc.getName(), seen, violations);
                } else if (!c.isInterface()) {
                    Arrays.stream(c.getDeclaredFields()).filter(f -> !Modifier.isStatic(f.getModifiers()))
                            .forEach(f -> collectLeaks(f.getGenericType(), false, path + "." + f.getName(), seen, violations));
                }
            }
            default -> { }
        }
    }

    private static boolean isEntity(Class<?> c) {
        return c.getSimpleName().endsWith("Entity") || c.isAnnotationPresent(jakarta.persistence.Entity.class)
                || c.isAnnotationPresent(jakarta.persistence.Embeddable.class) || c.isAnnotationPresent(jakarta.persistence.MappedSuperclass.class);
    }

    private static boolean isDomainType(Class<?> c) {
        return c.getPackageName().matches(".*\\.domain(\\..*)?") && !c.getSimpleName().endsWith("View");
    }

    // com.kista.<api|tradingcore|shared>.<모듈>
    private static String module(Class<?> c) {
        return Arrays.stream(c.getPackageName().split("\\.")).limit(4).collect(Collectors.joining("."));
    }

    private static Set<String> components(Class<?> c) {
        return Arrays.stream(c.getRecordComponents())
                .map(rc -> rc.getName() + ":" + rc.getGenericType().getTypeName())
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
