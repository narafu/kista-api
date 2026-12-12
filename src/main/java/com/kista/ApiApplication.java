package com.kista;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.modulith.Modulithic;
import org.springframework.scheduling.annotation.EnableScheduling;

// kista-web·kista-worker 진입점 — 한 애플리케이션이 kista.role로 역할을 나눈다. web 모듈과 매매 엔진 모듈을
// 모듈 패키지 단위로 스캔하고, :shared 빈은 PlatformAutoConfiguration이 등록한다(스캔하지 않는다). 진입점이 com.kista라 Modulith 검증 모델이 모든 모듈을 덮는다.
// 목록은 루트 패키지가 하나로 합쳐져도(05 ⑦) shared·테스트 지원 패키지가 스캔에 끌려오지 않게 모듈별로 적는다(가드 ApplicationScanScopeTest)
@SpringBootApplication(scanBasePackages = {
        "com.kista.app", "com.kista.benchmark", "com.kista.finance", "com.kista.market",
        "com.kista.notify", "com.kista.ops", "com.kista.user",
        "com.kista.account", "com.kista.broker", "com.kista.calendar",
        "com.kista.matching", "com.kista.tradingnotify", "com.kista.privacy",
        "com.kista.stats", "com.kista.trading"})
// 엔티티·JPA 리포지토리 자동구성 범위에 매매 엔진 패키지를 더한다 — @EntityScan·@EnableJpaRepositories를 여기 두면
// @WebMvcTest 슬라이스도 리포지토리를 만들려다 entityManagerFactory 없이 실패한다(자동구성 패키지는 JPA 자동구성이 켜질 때만 쓰인다)
// 같은 Registrar import라 기본값(자기 패키지)을 대체한다 — 스캔 목록과 같게 적는다
@AutoConfigurationPackage(basePackages = {
        "com.kista.app", "com.kista.benchmark", "com.kista.finance", "com.kista.market",
        "com.kista.notify", "com.kista.ops", "com.kista.user",
        "com.kista.account", "com.kista.broker", "com.kista.calendar",
        "com.kista.matching", "com.kista.tradingnotify", "com.kista.privacy",
        "com.kista.stats", "com.kista.trading"})
@ConfigurationPropertiesScan({ // trading-core 소유 @ConfigurationProperties
        "com.kista.account", "com.kista.broker", "com.kista.calendar",
        "com.kista.matching", "com.kista.tradingnotify", "com.kista.privacy",
        "com.kista.stats", "com.kista.trading"})
@Modulithic
@EnableScheduling
public class ApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }
}
