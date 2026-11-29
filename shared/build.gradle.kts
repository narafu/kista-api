plugins {
    java
    `java-test-fixtures`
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
    // package-info.java의 @ApplicationModule(OPEN) 선언 — shared.kernel/platform 모두 Modulith 모듈
    implementation(libs.spring.modulith.starter.core)

    // platform.persistence(JPA Auditing) — Spring/JPA 바인딩
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.spring.boot.starter.flyway) // platform.persistence(KistaFlywayConfig) — 스키마별 이력 마이그레이터
    implementation(libs.spring.boot.starter.web)

    // platform.security(SecurityConfig/JwtAuthFilter 등) — JWT 인증 스택
    implementation(libs.spring.boot.starter.security)
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server") // NimbusJwtDecoder

    // Observability — platform.metrics(MetricsConfig)의 io.micrometer.core.instrument.* 사용
    implementation(libs.micrometer.prometheus)
    implementation(libs.micrometer.otlp)

    // Apache HttpClient 5 — 직접 사용처는 없지만 런타임 classpath에 있으면 Spring이 RestClient 기본 요청 팩토리로 고른다(제거 시 전 어댑터 동작 변경 — R 단계에서 판단)
    implementation(libs.httpclient5)

    // platform.redis(RedisPubSubConfig) — trade.event 채널 공통 배선
    implementation("org.springframework.boot:spring-boot-starter-data-redis")

    // com.kista.shared.contract 요청 record의 Bean Validation·Swagger 어노테이션 — 소비 프로세스(root/trading-core)가 런타임 구현을 가진다
    compileOnly("jakarta.validation:jakarta.validation-api")
    compileOnly(libs.swagger.annotations)
    // platform.openapi NullMarkedRecordModelConverter — springdoc을 가진 소비 프로세스(root/trading-core)가 런타임 구현을 가진다
    compileOnly(libs.swagger.core)

    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    testCompileOnly("jakarta.validation:jakarta.validation-api") // contract 요청 record의 어노테이션 클래스
    testCompileOnly(libs.lombok)
    testAnnotationProcessor(libs.lombok)

    testImplementation(libs.spring.boot.starter.test)

    // DataJpaTestBase/WebMvcTestSupport + application-test.yml — root·trading-core 테스트가 소비
    testFixturesImplementation(libs.spring.boot.starter.data.jpa)
    testFixturesImplementation(libs.spring.boot.starter.data.jpa.test)
    testFixturesImplementation(libs.spring.boot.starter.security)
    // NullMarkedRecordSpecGuard — @NullMarked record 탐색(ArchUnit)·스펙 JSON 파싱·@Schema(name) 판독
    testFixturesImplementation(libs.archunit.junit5)
    testFixturesImplementation("tools.jackson.core:jackson-databind")
    testFixturesImplementation(libs.swagger.annotations)
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    enabled = false
}

tasks.named<Test>("test") {
    useJUnitPlatform()
    systemProperty("user.timezone", "Asia/Seoul")
}
