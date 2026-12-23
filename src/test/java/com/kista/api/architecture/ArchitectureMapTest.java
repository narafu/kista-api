package com.kista.api.architecture;

import com.kista.api.ApiApplication;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("아키텍처 맵(build/architecture-map)")
class ArchitectureMapTest {

    @Test
    @DisplayName("flows.yml이 실제 코드·레인·흐름만 참조하고, 아키텍처 맵을 생성한다")
    void flowsReferenceExistingCodeAndExport() {
        // 운영 코드만 — 테스트 클래스가 단순 이름 유일성 판정을 흐리지 않도록 제외
        var classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.kista");
        var map = ArchitectureMapExporter.load();

        assertThat(ArchitectureMapExporter.violations(map, classes)).isEmpty();

        // 프로세스 판별·KST 시각 계산 회귀 가드 — 개장·마감 배치는 cron이 아니라 거래일 openAt·closeAt 기준 1회 예약이고,
        // 예약을 맞추는 reconcile만 kista-worker에서 매시 :05에 돈다 (06 T3 이전의 22:00 개장 cron은 없어야 한다)
        var jobs = ArchitectureMapExporter.jobs(classes);
        assertThat(jobs).filteredOn(j -> j.name().equals("TradingBatchScheduler#reconcile"))
                .singleElement()
                .satisfies(j -> {
                    assertThat(j.process()).isEqualTo("kista-worker");
                    assertThat(j.times()).hasSize(24).contains("22:05");
                });
        assertThat(jobs).filteredOn(j -> j.name().startsWith("TradingBatchScheduler#"))
                .allSatisfy(j -> assertThat(j.times()).doesNotContain("22:00"));

        var modules = ModuleGraphExporter.graph(ApplicationModules.of(ApiApplication.class));
        // 단계 code: 클래스는 전부 모듈 소속이어야 하고, 오버레이 회귀 가드 — 마감 배치 락 단계는 trading을 거친다
        var moduleNames = modules.stream().map(ModuleGraphExporter.Module::name).collect(Collectors.toSet());
        assertThat(moduleNames).contains(ModuleGraphExporter.key("com.kista.api.notify"), ModuleGraphExporter.key("com.kista.tradingcore.notify"),
                ModuleGraphExporter.key("com.kista.shared.kernel")); // 모듈 키는 패키지 기준이라 두 알림 모듈이 구분된다
        assertThat(ArchitectureMapExporter.moduleViolations(map, classes, moduleNames)).isEmpty();
        var stepModules = ArchitectureMapExporter.stepModules(map, classes);
        assertThat(stepModules.get("close-batch").get("lock")).contains(ModuleGraphExporter.key("com.kista.tradingcore.trading"));

        ArchitectureMapExporter.write(modules, map, stepModules, jobs);

        // 셸·생성 데이터·복사된 뷰가 모두 출력에 있어야 한다
        assertThat(ArchitectureMapExporter.OUTPUT.resolve("index.html")).exists();
        assertThat(ArchitectureMapExporter.OUTPUT.resolve("data.js")).content().startsWith("window.DATA = ");
        assertThat(ArchitectureMapExporter.OUTPUT.resolve("views/structure.js")).exists();
    }
}
