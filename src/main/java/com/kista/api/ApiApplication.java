package com.kista.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.modulith.Modulithic;
import org.springframework.scheduling.annotation.EnableScheduling;

// kista-web·kista-worker 진입점 — 한 애플리케이션이 kista.role로 역할을 나눈다. web 모듈과 매매 엔진 모듈을
// 모듈 패키지 단위로 스캔하고, :shared 빈은 PlatformAutoConfiguration이 등록한다(스캔하지 않는다). Modulith 검증 모델에는 shared·tradingcore를 포함한다.
// 목록은 루트 패키지가 하나로 합쳐져도(05 ⑦) shared·테스트 지원 패키지가 스캔에 끌려오지 않게 모듈별로 적는다(가드 ApplicationScanScopeTest)
@SpringBootApplication(scanBasePackages = {
        "com.kista.api.app", "com.kista.api.benchmark", "com.kista.api.finance", "com.kista.api.market",
        "com.kista.api.notify", "com.kista.api.ops", "com.kista.api.user",
        "com.kista.tradingcore.account", "com.kista.tradingcore.broker", "com.kista.tradingcore.calendar",
        "com.kista.tradingcore.matching", "com.kista.tradingcore.notify", "com.kista.tradingcore.privacy",
        "com.kista.tradingcore.stats", "com.kista.tradingcore.trading"})
// 엔티티·JPA 리포지토리 자동구성 범위에 매매 엔진 패키지를 더한다 — @EntityScan·@EnableJpaRepositories를 여기 두면
// @WebMvcTest 슬라이스도 리포지토리를 만들려다 entityManagerFactory 없이 실패한다(자동구성 패키지는 JPA 자동구성이 켜질 때만 쓰인다)
// 같은 Registrar import라 기본값(자기 패키지)을 대체한다 — 스캔 목록과 같게 적는다
@AutoConfigurationPackage(basePackages = {
        "com.kista.api.app", "com.kista.api.benchmark", "com.kista.api.finance", "com.kista.api.market",
        "com.kista.api.notify", "com.kista.api.ops", "com.kista.api.user",
        "com.kista.tradingcore.account", "com.kista.tradingcore.broker", "com.kista.tradingcore.calendar",
        "com.kista.tradingcore.matching", "com.kista.tradingcore.notify", "com.kista.tradingcore.privacy",
        "com.kista.tradingcore.stats", "com.kista.tradingcore.trading"})
@ConfigurationPropertiesScan({ // trading-core 소유 @ConfigurationProperties
        "com.kista.tradingcore.account", "com.kista.tradingcore.broker", "com.kista.tradingcore.calendar",
        "com.kista.tradingcore.matching", "com.kista.tradingcore.notify", "com.kista.tradingcore.privacy",
        "com.kista.tradingcore.stats", "com.kista.tradingcore.trading"})
@Modulithic(additionalPackages = {"com.kista.shared", "com.kista.tradingcore"})
@EnableScheduling
public class ApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }
}
