package com.kista.api.architecture;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.role.EngineEndpoint;
import com.kista.shared.platform.web.ErrorCode;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// Caddy 라우팅(deploy/server/caddy/kista-api.caddy)의 @trading·@scheduler regex가 RoleRoutingGuard의 엔진 분류와 일치하는지 고정한다.
// 엔진 경로(핸들러가 com.kista.tradingcore 패키지이거나 @ConditionalOnWorkerRole·@EngineEndpoint)는 kista-worker로, 그 외 /api/**는 kista-web으로 가야 한다.
// 어긋나면 web이 엔진 요청을 503으로 거절하고(AccountBudgetLock은 JVM 로컬이라 엔진 요청은 worker에만 가야 한다), 라우팅이 컨트롤러를 못 따라가 404가 난
// 사고(2026-09-16 2단 경로, 2026-09-17 fida-orders)도 같은 검사로 막는다
// 스니펫 구조(내부 리스너 사이트 주소, 엔진 handle의 `vars engine 1`, handle_errors의 ENGINE_RESTARTING 본문)도 함께 고정한다
class CaddyRoutingTest {

    private static final Path CADDY_SNIPPET = Path.of("deploy/server/caddy/kista-api.caddy");
    // 엔진 분류 기준 — RoleRoutingGuard.ENGINE_PACKAGE와 같다
    private static final String ENGINE_PACKAGE = "com.kista.tradingcore.";
    // FIDA가 내부 주소(caddy:8080)로 호출하는 엔진 internal 경로 — 남은 /api/internal/** 핸들러는 이것 하나다
    private static final Set<String> ENGINE_INTERNAL_PATHS = Set.of("/api/internal/fida-orders");

    private static final Pattern TRADING_ROUTE = loadRoute("@trading");
    private static final Pattern SCHEDULER_ROUTE = loadRoute("@scheduler");

    @Test
    void enginePathsAreRoutedToWorker() {
        var engine = controllerPaths(true);

        // 디렉토리가 비어있으면(compileJava 미실행 등) 공허하게 통과하는 걸 방지
        assertThat(engine).isNotEmpty().containsAll(ENGINE_INTERNAL_PATHS);
        var misrouted = engine.stream()
                .filter(p -> !p.startsWith("/api/internal/") || ENGINE_INTERNAL_PATHS.contains(p))
                .filter(p -> !(SCHEDULER_ROUTE.matcher(p).matches() || TRADING_ROUTE.matcher(p).matches()))
                .toList();
        assertThat(misrouted).as("엔진(worker) 경로인데 @trading/@scheduler regex에 안 걸려 kista-web으로 새는 경로 — " + CADDY_SNIPPET + " 갱신 필요")
                .isEmpty();
    }

    // 공인 도메인으로 온 내부 API는 앱에 닿기 전에 404로 끊는다. 내부 주소(:8080)는 host 조건에 걸리지 않아 @trading을 타고 worker로 간다.
    // handle은 적힌 순서대로 하나만 실행되므로 @trading보다 앞에 있어야 한다. 실제 응답은 caddy 2.11.9 컨테이너로 확인(2026-12-24)
    @Test
    void internalPathsAreClosedOnPublicHostBeforeTradingRoute() throws IOException {
        var snippet = Files.readString(CADDY_SNIPPET);
        var guard = Pattern.compile("""
                \\t@internal_public \\{
                \\t\\thost \\{\\$API_DOMAIN}
                \\t\\tpath /api/internal/\\*
                \\t}
                \\thandle @internal_public \\{
                \\t\\trespond 404
                \\t}""").matcher(snippet);

        assertThat(guard.find()).as("@internal_public 404 — " + CADDY_SNIPPET).isTrue();
        assertThat(guard.end()).isLessThan(snippet.indexOf("handle @trading"));
        assertThat(ENGINE_INTERNAL_PATHS).allMatch(p -> p.startsWith("/api/internal/") && TRADING_ROUTE.matcher(p).matches());
    }

    // 익명 POST라 앱의 검증(@Size)보다 앞에서 큰 본문을 끊어야 한다 — 413 동작은 caddy 2.11.9 컨테이너로 확인(2026-12-24)
    @Test
    void clientErrorReportBodyIsLimited() throws IOException {
        assertThat(Files.readString(CADDY_SNIPPET))
                .containsPattern("(?m)^\\trequest_body /api/client-errors \\{\\s+max_size 32KB\\s+}");
    }

    @Test
    void nonEnginePathsAreNotRoutedToWorker() {
        var web = controllerPaths(false);

        assertThat(web).isNotEmpty();
        var captured = web.stream()
                .filter(p -> TRADING_ROUTE.matcher(p).matches() || SCHEDULER_ROUTE.matcher(p).matches())
                .toList();
        assertThat(captured).as("kista-web 경로인데 @trading/@scheduler regex에 걸려 worker로 가는 경로 — " + CADDY_SNIPPET + " regex 축소 필요")
                .isEmpty();
    }

    // 스케쥴러 수동 트리거는 깊이와 무관하게 kista-worker로 가야 한다 — `/**` path 매처가 2단 경로(옛 kbland-price-index/full-refresh)를 놓치던 결함 재발 방지
    @Test
    void schedulerPathsAreRoutedToWorker() {
        var schedulerPaths = controllerPaths(true).stream()
                .filter(p -> p.startsWith("/api/admin/scheduler/"))
                .toList();

        assertThat(schedulerPaths).isNotEmpty();
        assertThat(schedulerPaths).allMatch(p -> SCHEDULER_ROUTE.matcher(p).matches(),
                "@scheduler regex에 매치 — " + CADDY_SNIPPET);
    }

    // 사이트 줄은 공인 도메인과 내부 리스너 두 주소다 — kista-ui 서버 호출은 API_BASE_URL=http://caddy:8080 하나로 와서 같은 @trading·@scheduler 분기를 탄다(05 지침서 7절)
    @Test
    void siteServesPublicDomainAndInternalListener() {
        var site = snippetLines().stream().filter(l -> l.endsWith("{")).findFirst().orElseThrow();

        assertThat(site).isEqualTo("{$API_DOMAIN}, http://:8080 {");
    }

    // worker 재시작 중 Caddy가 만든 502·503·504는 엔진 대역에서만 ENGINE_RESTARTING problem+json으로 바뀐다.
    // handle_errors는 matcher를 다시 적지 않고 엔진 handle이 심은 `vars engine 1`로 가르므로, kista-worker로 보내는 handle은 모두 그 값을 심어야 한다
    @Test
    void engineHandlesMarkVarsAndErrorsAnswerEngineRestarting() {
        var lines = snippetLines();
        var workerHandles = blocks(lines, "handle @").stream()
                .filter(b -> b.stream().anyMatch(l -> l.startsWith("reverse_proxy kista-worker:")))
                .toList();
        assertThat(workerHandles).hasSize(2) // @scheduler·@trading
                .allMatch(b -> b.contains("vars engine 1"), "kista-worker handle이 `vars engine 1`을 심는다");
        // `handle /path {`·`route {` 등 다른 꼴로 kista-worker에 보내는 블록이 생기면 위 검사가 못 보므로 개수로 막는다
        assertThat(lines.stream().filter(l -> l.startsWith("reverse_proxy kista-worker:")).count())
                .as("kista-worker로 보내는 곳은 위 named handle뿐이다").isEqualTo(workerHandles.size());

        var errors = blocks(lines, "handle_errors ");
        assertThat(errors).hasSize(1);
        var block = errors.getFirst();
        assertThat(block.getFirst()).isEqualTo("handle_errors 502 503 504 {");
        // import site-headers가 빠지면 엔진 503 응답에서 HSTS 등 보안 헤더가 빠진다(스니펫 주석, 2026-11-24 실측)
        assertThat(block).contains("@engine vars engine 1", "import site-headers",
                "header Content-Type application/problem+json", "header Retry-After 30");
        var respond = block.stream().filter(l -> l.startsWith("respond ")).findFirst().orElseThrow();
        assertThat(respond)
                .contains("\"code\":\"" + ErrorCode.ENGINE_RESTARTING.name() + "\"", "\"status\":503")
                .endsWith(" 503");
    }

    // 스니펫에서 named matcher의 path_regexp 값 추출 — Go RE2와 Java regex는 이 패턴 범위(그룹·선택·수량자)에서 동일하게 동작
    private static Pattern loadRoute(String matcherName) {
        var prefix = matcherName + " path_regexp ";
        try {
            var line = Files.readAllLines(CADDY_SNIPPET).stream()
                    .map(String::strip)
                    .filter(l -> l.startsWith(prefix))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(CADDY_SNIPPET + "에 " + prefix + "매처가 없음"));
            return Pattern.compile(line.substring(prefix.length()).strip());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // 주석·빈 줄을 뺀 스니펫 줄(앞뒤 공백 제거)
    private static List<String> snippetLines() {
        try {
            return Files.readAllLines(CADDY_SNIPPET).stream()
                    .map(String::strip)
                    .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // `prefix`로 시작해 `{`로 끝나는 줄마다 짝 `}`까지의 블록(여는 줄 포함) — 중괄호 깊이로 자른다
    private static List<List<String>> blocks(List<String> lines, String prefix) {
        var result = new ArrayList<List<String>>();
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).startsWith(prefix) || !lines.get(i).endsWith("{")) continue;
            var block = new ArrayList<String>();
            int depth = 0;
            for (int j = i; j < lines.size(); j++) {
                var line = lines.get(j);
                block.add(line);
                depth += braceDelta(line);
                if (depth == 0) break;
            }
            result.add(block);
        }
        return result;
    }

    // respond 본문의 JSON 중괄호는 백틱 안이라 세지 않는다
    private static int braceDelta(String line) {
        var code = line.replaceAll("`[^`]*`", "");
        return (int) (code.chars().filter(c -> c == '{').count() - code.chars().filter(c -> c == '}').count());
    }

    // 컨트롤러 경로(클래스 @RequestMapping × 메서드 매핑) 수집 — engine=true면 엔진 컨트롤러, false면 그 외(RoleRoutingGuard 분류와 동일)
    private static Set<String> controllerPaths(boolean engine) {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPath(Path.of("build/classes/java/main")).stream()
                .filter(c -> c.isAnnotatedWith(RestController.class) || c.isAnnotatedWith(Controller.class))
                .map(JavaClass::reflect)
                .filter(c -> isEngine(c) == engine)
                .flatMap(CaddyRoutingTest::paths)
                .filter(p -> p.startsWith("/api/"))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean isEngine(Class<?> controller) {
        return controller.getName().startsWith(ENGINE_PACKAGE)
                || AnnotatedElementUtils.hasAnnotation(controller, ConditionalOnWorkerRole.class)
                || AnnotatedElementUtils.hasAnnotation(controller, EngineEndpoint.class);
    }

    private static Stream<String> paths(Class<?> controller) {
        var bases = mappingPaths(AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class));
        return Arrays.stream(controller.getDeclaredMethods())
                .map(m -> AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class))
                .filter(Objects::nonNull)
                .flatMap(m -> bases.stream().flatMap(b -> mappingPaths(m).stream().map(p -> normalize(b + "/" + p))));
    }

    // 경로 미지정 매핑(@GetMapping 단독 등)은 상위 경로 그대로
    private static List<String> mappingPaths(RequestMapping mapping) {
        return mapping == null || mapping.path().length == 0 ? List.of("") : List.of(mapping.path());
    }

    // 경로 변수({id})를 실제 세그먼트로 치환하고 중복·끝 슬래시 정리
    private static String normalize(String path) {
        var p = ("/" + path).replaceAll("\\{[^}]+}", "x").replaceAll("/+", "/");
        return p.length() > 1 && p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
    }
}
