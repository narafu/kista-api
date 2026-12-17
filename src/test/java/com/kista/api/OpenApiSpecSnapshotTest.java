package com.kista.api;

import com.kista.shared.support.NullMarkedRecordSpecGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.skyscreamer.jsonassert.JSONCompare;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.skyscreamer.jsonassert.JSONCompareResult;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

// 지침서 02 T1 — 공개 스펙(/api-docs) 전체를 기준 파일과 비교해 와이어 계약(경로·필드 이름·타입·required·스키마 이름)이 몰래 바뀌는 것을 막는다.
// 의도한 변경은 KISTA_UPDATE_SPEC_SNAPSHOT=true로 이 테스트만 다시 돌려 기준을 갱신하고 같은 커밋에 넣는다(kista-ui는 스펙을 다시 받아 타입을 만든다)
// 설정은 OpenApiNullMarkedRecordContractTest와 같다 — 같은 Spring 컨텍스트를 재사용한다
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "kista.role=web")
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 연결 컨텍스트 로드
class OpenApiSpecSnapshotTest {

    private static final Path SNAPSHOT = Path.of("src/test/resources/openapi/spec-snapshot.json"); // 기준 스펙(servers 제외·키 정렬)
    private static final Path ACTUAL = Path.of("build/openapi/spec-snapshot-actual.json"); // 실패 시 비교용 현재 스펙
    private static final String UPDATE_ENV = "KISTA_UPDATE_SPEC_SNAPSHOT";
    // 객체 키를 정렬해 쓴다 — 기준 파일의 diff가 springdoc 출력 순서에 흔들리지 않게(배열 순서는 와이어 의미라 그대로)
    private static final JsonMapper MAPPER = JsonMapper.builder().enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED).build();

    @LocalServerPort
    private int port; // RANDOM_PORT로 뜬 서버 포트

    @Test
    void 공개_스펙은_기준_스냅샷과_같다() throws Exception {
        // 실행마다 달라지는 값(서버 주소의 임의 포트)을 뺀다
        ObjectNode actual = (ObjectNode) MAPPER.readTree(NullMarkedRecordSpecGuard.fetchSpec(port, ACTUAL));
        actual.remove("servers");
        String actualText = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n";
        Files.writeString(ACTUAL, actualText);

        if ("true".equals(System.getenv(UPDATE_ENV))) {
            Files.createDirectories(SNAPSHOT.getParent());
            Files.writeString(SNAPSHOT, actualText);
            return;
        }
        assertThat(SNAPSHOT).as("기준 스냅샷이 없다 — %s=true로 이 테스트를 돌려 만든다", UPDATE_ENV).exists();

        // STRICT: 배열 순서(enum·required)까지 같아야 하고 필드 추가도 차이로 본다
        JSONCompareResult result = JSONCompare.compareJSON(Files.readString(SNAPSHOT), actualText, JSONCompareMode.STRICT);
        assertThat(result.passed())
                .as("""
                        공개 스펙이 기준 스냅샷(%s)과 다르다(현재 스펙: %s).
                        의도한 변경이면 %s=true ./gradlew test --tests %s --rerun 으로 갱신해 같은 커밋에 넣고 kista-ui 쪽 스펙 재생성을 알린다(fable-review 중이면 cross-repo.md).
                        의도하지 않았으면(02의 View·Command 치환 등) 필드 이름·타입·required를 되돌리고, 스키마 이름만 바뀌었으면 @Schema(name)으로 맞춘다.
                        %s""",
                        SNAPSHOT, ACTUAL, UPDATE_ENV, getClass().getSimpleName(), result.getMessage())
                .isTrue();
    }
}
