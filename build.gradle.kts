plugins {
    java
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.mgmt)
}

group = "com.kista"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

repositories {
    mavenCentral()
}

// Spring Boot BOM은 Spring Modulith 버전을 관리하지 않으므로 별도 BOM platform import 필요
dependencyManagement {
    imports {
        mavenBom(libs.spring.modulith.bom.get().toString())
    }
}

dependencies {
    // Spring Boot Core
    implementation(libs.spring.boot.starter.web)
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.actuator)

    // Database
    runtimeOnly(libs.postgresql)
    implementation(libs.spring.boot.starter.flyway)
    runtimeOnly(libs.flyway.postgresql)

    // Redis (Upstash 블랙리스트 + 캐시)
    implementation("org.springframework.boot:spring-boot-starter-data-redis")

    // Security & JWT
    implementation(libs.spring.boot.starter.security)
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server") // NimbusJwtDecoder+NimbusJwtEncoder (ECC P-256 JWKS 검증/발급)

    // API Documentation
    implementation(libs.springdoc.openapi.webmvc.ui)

    // Observability — shared.platform.metrics(MetricsConfig)가 사용
    implementation(libs.micrometer.prometheus)
    implementation(libs.micrometer.otlp)
    implementation(libs.spring.boot.opentelemetry)

    // Apache HttpClient 5 — 직접 사용처는 없지만 런타임 classpath에 있으면 Spring이 RestClient 기본 요청 팩토리로 고른다(제거 시 전 어댑터 동작 변경 — R 단계에서 판단)
    implementation(libs.httpclient5)

    // Firebase
    implementation(libs.firebase.admin)

    // Spring Modulith (버전은 위 dependencyManagement BOM import가 관리)
    implementation(libs.spring.modulith.starter.core)
    implementation(libs.spring.modulith.events.api)
    implementation(libs.spring.modulith.events.jdbc)
    implementation(libs.spring.modulith.events.jackson) // EventSerializer 빈 제공 (JdbcEventPublicationAutoConfiguration 필수 의존성 — 브리프 미기재)

    // Lombok (컴파일 타임 코드 생성)
    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    testCompileOnly(libs.lombok)
    testAnnotationProcessor(libs.lombok)

    // Testing
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.security.test)
    testImplementation(libs.spring.boot.starter.security.test)
    testImplementation(libs.archunit.junit5)
    // Boot 4 기술별 테스트 슬라이스 분리 — @WebMvcTest / @DataJpaTest+@AutoConfigureTestDatabase / TestRestTemplate
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.data.jpa.test)
    testImplementation(libs.spring.boot.starter.jdbc.test)
    testImplementation(libs.spring.boot.resttestclient)
    testImplementation(libs.spring.boot.http.client)
    testImplementation(libs.spring.boot.restclient)
    // Spring Modulith 테스트 지원 (ApplicationModuleTest) + 모듈 구조 다이어그램 생성
    testImplementation(libs.spring.modulith.starter.test)
    testImplementation(libs.spring.modulith.docs)
    // admin 내부 API HTTP 어댑터 테스트용
    testImplementation(libs.okhttp.mockwebserver3)
    // NullMarkedRecordSpecGuard — @NullMarked record 탐색(ArchUnit)·스펙 JSON 파싱
    testImplementation("tools.jackson.core:jackson-databind")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("app.jar")
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        // 로컬 PostgreSQL·Redis 필요 테스트는 기본 test 태스크에서 제외 — 별도 integration 태스크 사용
        excludeTags("integration")
    }
    maxHeapSize = "2g" // Boot 4 테스트 슬라이스 세분화로 캐시되는 ApplicationContext 수 증가 — 기본 힙으로 OOM 발생
    jvmArgs("-XX:+EnableDynamicAgentLoading")
    systemProperty("user.timezone", "Asia/Seoul") // 테스트도 KST로 고정 — host TZ 무관하게 일관성 보장
    System.getProperty("kista.test-db-name")?.let { systemProperty("kista.test-db-name", it) } // 빈 DB 마이그레이션 검증용 — 지정 시 kistadb_test 대신 사용
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "dynamic")
    // CaddyRoutingTest·TradingWindowsFileTest가 읽는 비-클래스패스 파일 — 입력 선언이 없으면 파일만 바뀐 경우 테스트가 up-to-date로 생략된다
    inputs.file("deploy/server/caddy/kista-api.caddy")
    inputs.file("deploy/server/trading-windows")
}

// 로컬 PostgreSQL·Redis(docker compose) 필요 통합 테스트 전용 태스크 — ./gradlew integration
tasks.register<Test>("integration") {
    group = "verification"
    description = "로컬 PostgreSQL·Redis 필요 통합 테스트 (*IT.java, @Tag(\"integration\"))"
    // Gradle 9부터 직접 등록한 Test 태스크는 test 소스셋을 자동으로 쓰지 않는다 — 생략하면 NO-SOURCE로 조용히 통과
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("integration")
    }
    jvmArgs("-XX:+EnableDynamicAgentLoading")
    systemProperty("user.timezone", "Asia/Seoul")
    systemProperty("kista.test-db-name", System.getProperty("kista.test-db-name") ?: "kistadb_it") // 행을 커밋하는 IT 전용 DB — test 태스크(kistadb_test)와 분리. -D로 지정하면 그 DB를 쓴다
}
