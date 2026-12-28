package com.kista.api.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// 설정 기본값은 application.yml 한 곳에 둔다 — @Value("${key:기본값}")로 코드에도 두면 yml과 값이 갈라져도 알 수 없다(13 U9).
// 스캔: main 소스의 @Value 안 플레이스홀더. yml의 ${ENV:기본값}은 대상이 아니다
class ConfigDefaultsInYamlTest {

    private static final Path SOURCE_ROOT = Path.of("src/main/java");
    private static final Pattern VALUE_ANNOTATION = Pattern.compile("@Value\\(\\s*\"([^\"]*)\"\\s*\\)");
    private static final Pattern PLACEHOLDER_WITH_DEFAULT = Pattern.compile("\\$\\{[^}:]+:[^}]*}");

    @Test
    void valueAnnotations_mustNotCarryDefaults() throws IOException {
        List<String> violations = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.walk(SOURCE_ROOT)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                Matcher value = VALUE_ANNOTATION.matcher(Files.readString(file));
                while (value.find()) {
                    scanned++;
                    if (PLACEHOLDER_WITH_DEFAULT.matcher(value.group(1)).find()) {
                        violations.add(file + " -> " + value.group(1));
                    }
                }
            }
        }
        // 스캔 대상이 비면 규칙이 조용히 통과하므로 @Value가 실제로 잡히는지 확인
        assertThat(scanned).isPositive();
        assertThat(violations).as("@Value 기본값은 application.yml로 옮긴다").isEmpty();
    }
}
