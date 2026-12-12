package com.kista.api.architecture;

import com.kista.api.ApiApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// 앱 진입점의 스캔 범위를 모듈 목록으로 고정한다 — 루트 패키지가 하나로 합쳐져도(05 ⑦) shared(PlatformAutoConfiguration이 등록)와
// 테스트 지원 패키지가 컴포넌트 스캔에 끌려 들어오지 않게 한다
class ApplicationScanScopeTest {

    @Test
    @DisplayName("컴포넌트 스캔과 자동구성 패키지는 엔진·web 모듈 패키지뿐이다")
    void componentScanCoversEngineAndWebModulesOnly() {
        var expected = Stream.of(ModuleGroups.WEB, ModuleGroups.ENGINE).flatMap(java.util.List::stream).toList();

        assertThat(ApiApplication.class.getAnnotation(SpringBootApplication.class).scanBasePackages())
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(ApiApplication.class.getAnnotation(AutoConfigurationPackage.class).basePackages())
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    @DisplayName("@ConfigurationProperties 스캔은 엔진 모듈 패키지뿐이다")
    void configurationPropertiesScanCoversEngineModulesOnly() {
        assertThat(ApiApplication.class.getAnnotation(ConfigurationPropertiesScan.class).value())
                .containsExactlyInAnyOrderElementsOf(ModuleGroups.ENGINE);
    }
}
