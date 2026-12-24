package com.kista.api.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.core.NamedInterface;

import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

// Modulith 모듈 그래프를 아키텍처 맵 데이터(DATA.modules)로 조립한다
final class ModuleGraphExporter {

    private ModuleGraphExporter() {
    }

    // project: :api / :trading-core / :shared(루트 패키지 api·tradingcore·shared 라벨), deps: 이 모듈이 다른 모듈을 참조하는 클래스 단위 목록
    record Module(String name, String project, List<String> namedInterfaces,
                  List<String> listenedEvents, List<Dependency> deps) {
    }

    // Comparable — TreeSet으로 중복 제거 + 결정적 순서
    record Dependency(String target, String type, String source, String targetType) implements Comparable<Dependency> {
        private static final Comparator<Dependency> ORDER = Comparator.comparing(Dependency::target)
                .thenComparing(Dependency::type).thenComparing(Dependency::source).thenComparing(Dependency::targetType);

        @Override
        public int compareTo(Dependency other) {
            return ORDER.compare(this, other);
        }
    }

    // 프로세스별 모델을 합친다 — 모듈 키는 com.kista 아래 두 세그먼트(api.notify / tradingcore.trading)라 루트마다 구분되고,
    // 두 모델에 모두 있는 shared 모듈은 한 번만 남긴다
    static List<Module> graph(ApplicationModules... models) {
        var merged = new TreeMap<String, Module>();
        for (var modules : models) {
            modules.forEach(m -> merged.putIfAbsent(name(m), toModule(m, modules)));
        }
        return List.copyOf(merged.values());
    }

    private static Module toModule(ApplicationModule module, ApplicationModules modules) {
        // 클래스 단위 의존 수집
        var deps = module.getDirectDependencies(modules).stream()
                .map(d -> new Dependency(name(d.getTargetModule()), d.getDependencyType().name(),
                        d.getSourceType().getSimpleName(), d.getTargetType().getSimpleName()))
                .collect(Collectors.toCollection(TreeSet::new));

        var name = name(module);
        return new Module(
                name,
                project(module.getBasePackage().getName()),
                module.getNamedInterfaces().stream().filter(NamedInterface::isNamed).map(NamedInterface::getName).sorted().toList(),
                module.getEventsListenedTo(modules).stream().map(JavaClass::getSimpleName).sorted().distinct().toList(),
                List.copyOf(deps));
    }

    private static String name(ApplicationModule module) {
        return key(module.getBasePackage().getName());
    }

    // 모듈 키 — 기본 패키지에서 com.kista.를 뗀 것. ArchitectureMapExporter.moduleOf와 같은 규칙
    static String key(String basePackage) {
        return basePackage.replaceFirst("^com\\.kista\\.", "");
    }

    // 모듈 묶음(ModuleGroups)으로 라벨 판별 — 출력 라벨 값은 기존 그대로
    // ponytail: 라벨은 옛 Gradle 이름을 JS 그룹 id로 유지 — 바꾸면 map/views/structure.js·map/index.html 범례와 함께 개명
    private static String project(String basePackage) {
        if (ModuleGroups.ENGINE.contains(basePackage)) return ":trading-core";
        if (ModuleGroups.SHARED.contains(basePackage)) return ":shared";
        return ":api";
    }
}
