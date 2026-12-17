package com.kista.api;

import com.kista.shared.support.NullMarkedRecordSpecGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

// 지침서 02 T1 — 공개 스펙(/api-docs) 전체를 기준 파일과 비교해 와이어 계약(경로·필드 이름·타입·required·스키마 이름)이 몰래 바뀌는 것을 막는다.
// 의도한 변경은 KISTA_UPDATE_SPEC_SNAPSHOT=true로 이 테스트만 다시 돌려 기준을 갱신하고 같은 커밋에 넣는다(kista-ui는 스펙을 다시 받아 타입을 만든다)
// 설정은 OpenApiNullMarkedRecordContractTest와 같다 — 같은 Spring 컨텍스트를 재사용한다
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "kista.role=web")
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 연결 컨텍스트 로드
class OpenApiSpecSnapshotTest {

    static final Path SNAPSHOT = Path.of("src/test/resources/openapi/spec-snapshot.json"); // 기준 스펙(정규화·키 정렬)
    private static final Path ACTUAL = Path.of("build/openapi/spec-snapshot-actual.json"); // 실패 시 비교용 현재 스펙
    private static final String UPDATE_ENV = "KISTA_UPDATE_SPEC_SNAPSHOT";
    private static final int MAX_REPORTED_DIFFS = 30; // 실패 메시지에 싣는 차이 경로 수
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @LocalServerPort
    private int port; // RANDOM_PORT로 뜬 서버 포트

    @Test
    void 공개_스펙은_기준_스냅샷과_같다() throws Exception {
        JsonNode actual = normalize(MAPPER.readTree(NullMarkedRecordSpecGuard.fetchSpec(port, ACTUAL)));
        String actualText = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n";
        Files.writeString(ACTUAL, actualText);

        if ("true".equals(System.getenv(UPDATE_ENV))) {
            Files.createDirectories(SNAPSHOT.getParent());
            Files.writeString(SNAPSHOT, actualText);
            return;
        }
        assertThat(SNAPSHOT).as("기준 스냅샷이 없다 — %s=true로 이 테스트를 돌려 만든다", UPDATE_ENV).exists();

        List<String> diffs = new ArrayList<>();
        diff("", MAPPER.readTree(Files.readString(SNAPSHOT)), actual, diffs);
        assertThat(diffs)
                .as("""
                        공개 스펙이 기준 스냅샷(%s)과 다르다(현재 스펙: %s, 앞 %d개 경로만 표시).
                        의도한 변경이면 %s=true ./gradlew test --tests %s --rerun 으로 갱신해 같은 커밋에 넣고 kista-ui 쪽 스펙 재생성을 알린다(fable-review 중이면 cross-repo.md).
                        의도하지 않았으면(02의 View·Command 치환 등) 필드 이름·타입·required를 되돌리고, 스키마 이름만 바뀌었으면 @Schema(name)으로 맞춘다""",
                        SNAPSHOT, ACTUAL, MAX_REPORTED_DIFFS, UPDATE_ENV, getClass().getSimpleName())
                .isEmpty();
    }

    // 실행마다 달라지는 값(서버 주소의 임의 포트)을 빼고 객체 키를 정렬한다 — 배열 순서는 와이어 의미(enum·required 순서)라 그대로 둔다
    static JsonNode normalize(JsonNode spec) {
        ObjectNode copy = (ObjectNode) spec.deepCopy();
        copy.remove("servers");
        return sorted(copy);
    }

    private static JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            ObjectNode out = MAPPER.createObjectNode();
            new TreeSet<>(node.propertyNames()).forEach(name -> out.set(name, sorted(node.get(name))));
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = MAPPER.createArrayNode();
            node.forEach(element -> out.add(sorted(element)));
            return out;
        }
        return node;
    }

    // 기준과 현재가 갈리는 JSON 경로를 모은다(상한까지)
    private static void diff(String path, JsonNode expected, JsonNode actual, List<String> out) {
        if (out.size() >= MAX_REPORTED_DIFFS || expected.equals(actual)) return;
        if (expected.isObject() && actual.isObject()) {
            TreeSet<String> names = new TreeSet<>(expected.propertyNames());
            names.addAll(actual.propertyNames());
            for (String name : names) {
                String child = path + "/" + name;
                if (!expected.has(name)) out.add("추가 " + child);
                else if (!actual.has(name)) out.add("삭제 " + child);
                else diff(child, expected.get(name), actual.get(name), out);
                if (out.size() >= MAX_REPORTED_DIFFS) return;
            }
            return;
        }
        if (expected.isArray() && actual.isArray() && expected.size() == actual.size()) {
            for (int i = 0; i < expected.size(); i++) diff(path + "/" + i, expected.get(i), actual.get(i), out);
            return;
        }
        out.add("변경 " + (path.isEmpty() ? "/" : path) + ": " + abbreviate(expected) + " → " + abbreviate(actual));
    }

    private static String abbreviate(JsonNode node) {
        String text = node.toString();
        return text.length() <= 120 ? text : text.substring(0, 117) + "...";
    }
}
