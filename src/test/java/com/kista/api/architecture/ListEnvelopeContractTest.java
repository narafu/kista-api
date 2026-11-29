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
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// 목록 규약 가드 — 컬렉션 응답은 객체 봉투(Items·CursorPage)만 쓴다(docs/agents/ui-api-contract.md "목록 엔드포인트 규약").
// 제외: 내부 API(/api/internal/** — 프로세스 경계 wire, InternalApiContractTest 소관),
// Map 반환(id로 찾는 JSON 객체 — 예: trading-cycles/previews), 리스트 필드를 가진 단일 객체 응답(봉투가 아닌 record라 검사 대상 아님)
@DisplayName("목록 봉투 규칙")
class ListEnvelopeContractTest {

    @Test
    @DisplayName("공개 API 핸들러는 배열·Collection을 그대로 반환하지 않는다")
    void public_handlers_must_not_return_bare_collections() {
        List<String> violations = new ArrayList<>();
        int handlerCount = 0;
        int envelopeCount = 0;
        // 루트 테스트 classpath에 :trading-core main이 있어 두 서브프로젝트 컨트롤러를 함께 검사한다
        for (JavaClass controller : new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.kista")) {
            if (!controller.isAnnotatedWith(RestController.class)) continue;
            String[] classPaths = InternalApiContractTest.classPaths(controller);
            for (JavaMethod method : controller.getMethods()) {
                Method reflected = method.reflect();
                List<String> methodPaths = InternalApiContractTest.handlerPaths(reflected);
                if (methodPaths == null || InternalApiContractTest.isInternal(classPaths, methodPaths)) continue;
                handlerCount++;
                Class<?> body = bodyType(reflected.getGenericReturnType());
                if (body == Items.class || body == CursorPage.class) envelopeCount++;
                // 배열·Iterable(List·Set·Collection 등)을 그대로 내보내면 위반
                if (body.isArray() || Iterable.class.isAssignableFrom(body)) violations.add(method.getFullName());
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
}
