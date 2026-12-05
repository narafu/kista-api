package com.kista.api.architecture;

import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.Items;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// 목록 규약 가드 — 컬렉션 응답은 객체 봉투(Items·CursorPage)만 쓴다(docs/agents/ui-api-contract.md "목록 엔드포인트 규약").
// 제외: 내부 API(/api/internal/** — 프로세스 경계 wire, kista-api.caddy·FidaOrderController 소관),
// Map 반환(id로 찾는 JSON 객체 — 예: trading-cycles/previews), 리스트 필드를 가진 단일 객체 응답(봉투가 아닌 record라 검사 대상 아님)
@DisplayName("목록 봉투 규칙")
class ListEnvelopeContractTest {

    @Test
    @DisplayName("공개 API 핸들러는 배열·Collection을 그대로 반환하지 않는다")
    void public_handlers_must_not_return_bare_collections() {
        List<String> violations = new ArrayList<>();
        int handlerCount = 0;
        int envelopeCount = 0;
        // 한 classpath에 api·tradingcore main이 함께 있어 두 루트 패키지 컨트롤러를 함께 검사한다
        for (JavaClass controller : new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.kista")) {
            if (!controller.isAnnotatedWith(RestController.class)) continue;
            String[] classPaths = classPaths(controller);
            for (JavaMethod method : controller.getMethods()) {
                Method reflected = method.reflect();
                List<String> methodPaths = handlerPaths(reflected);
                if (methodPaths == null || isInternal(classPaths, methodPaths)) continue;
                handlerCount++;
                Class<?> body = bodyType(reflected.getGenericReturnType());
                if (body == Items.class || body == CursorPage.class) envelopeCount++;
                // 배열·Iterable(List·Set·Collection 등)을 그대로 내보내면 위반 — byte[]는 파일 본문(CSV 내보내기 등)이라 제외
                if ((body.isArray() && body != byte[].class) || Iterable.class.isAssignableFrom(body)) violations.add(method.getFullName());
            }
        }
        // 스캔이 비면 규칙이 공허하게 통과한다 — 핸들러와 봉투 사용처가 실제로 잡히는지 함께 확인
        assertThat(handlerCount).as("검사 대상 공개 API 핸들러 수").isGreaterThan(50);
        assertThat(envelopeCount).as("Items·CursorPage를 반환하는 핸들러 수").isGreaterThan(20);
        assertThat(violations).as("컬렉션을 봉투 없이 반환하는 핸들러").isEmpty();
    }

    // 응답 body 타입의 raw 클래스 — ResponseEntity<T>는 T로 벗긴다
    private static Class<?> bodyType(Type type) {
        if (type instanceof ParameterizedType p) {
            Class<?> raw = (Class<?>) p.getRawType();
            return raw == ResponseEntity.class ? bodyType(p.getActualTypeArguments()[0]) : raw;
        }
        return type instanceof Class<?> c ? c : Object.class;
    }

    private static final String INTERNAL_PREFIX = "/api/internal";

    // 컨트롤러 클래스 레벨 @RequestMapping 경로 — 없으면 빈 접두사
    static String[] classPaths(JavaClass controller) {
        return controller.tryGetAnnotationOfType(RequestMapping.class)
                .map(a -> a.value().length > 0 ? a.value() : a.path())
                .filter(p -> p.length > 0)
                .orElse(new String[]{""});
    }

    // 핸들러 메서드의 매핑 경로 — 매핑 어노테이션이 없으면 null(핸들러 아님), 경로 생략 시 빈 문자열
    static List<String> handlerPaths(Method m) {
        String[] paths;
        if (m.isAnnotationPresent(GetMapping.class)) paths = merge(m.getAnnotation(GetMapping.class).value(), m.getAnnotation(GetMapping.class).path());
        else if (m.isAnnotationPresent(PostMapping.class)) paths = merge(m.getAnnotation(PostMapping.class).value(), m.getAnnotation(PostMapping.class).path());
        else if (m.isAnnotationPresent(PutMapping.class)) paths = merge(m.getAnnotation(PutMapping.class).value(), m.getAnnotation(PutMapping.class).path());
        else if (m.isAnnotationPresent(PatchMapping.class)) paths = merge(m.getAnnotation(PatchMapping.class).value(), m.getAnnotation(PatchMapping.class).path());
        else if (m.isAnnotationPresent(DeleteMapping.class)) paths = merge(m.getAnnotation(DeleteMapping.class).value(), m.getAnnotation(DeleteMapping.class).path());
        else if (m.isAnnotationPresent(RequestMapping.class)) paths = merge(m.getAnnotation(RequestMapping.class).value(), m.getAnnotation(RequestMapping.class).path());
        else return null;
        return paths.length == 0 ? List.of("") : List.of(paths);
    }

    private static String[] merge(String[] value, String[] path) {
        return Stream.concat(Arrays.stream(value), Arrays.stream(path)).toArray(String[]::new);
    }

    // 클래스 경로 × 메서드 경로 조합 중 하나라도 /api/internal로 시작하면 내부 API(FIDA)
    static boolean isInternal(String[] classPaths, List<String> methodPaths) {
        return Arrays.stream(classPaths).anyMatch(c -> methodPaths.stream().anyMatch(m -> (c + m).startsWith(INTERNAL_PREFIX)));
    }
}
