package com.kista.api.architecture;

import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaConstructorReference;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

// 테스트는 핵심 도메인 record를 TradingFixtures 빌더로만 만든다 — record 필드가 바뀌면 fixture 한 곳만 고치게(07 T1)
// 예외: fixture 자신(tradingcore.support)과 생성자·compact 정규화를 직접 검증하는 도메인 모델 패키지 테스트
class TestFixtureConstructorTest {

    private static final Path TEST_CLASSES = Path.of("build/classes/java/test");

    // 생성자 직접 호출을 막는 대상 — 편의 생성자(StrategyCycle 7·8인자, Order 14인자)와 생성자 참조(::new)도 같이 잡힌다
    private static final Set<String> GUARDED = Stream.of(Strategy.class, StrategyCycle.class, CyclePosition.class, Order.class, Account.class)
            .map(Class::getName)
            .collect(Collectors.toUnmodifiableSet());

    @Test
    void tests_must_build_core_domain_records_through_fixtures() {
        // main 매퍼·팩토리는 생성자를 정당하게 부르므로 테스트 산출물만 본다
        JavaClasses testClasses = new ClassFileImporter().importPath(TEST_CLASSES);
        assertThat(testClasses).isNotEmpty();

        noClasses()
                .that().resideOutsideOfPackages(
                        "com.kista.tradingcore.support..",
                        "com.kista.tradingcore.trading.domain.model..",
                        "com.kista.tradingcore.account.domain.model..")
                .should().accessTargetWhere(DescribedPredicate.describe(
                        "core domain record constructor call or reference",
                        (JavaAccess<?> access) -> (access instanceof JavaConstructorCall || access instanceof JavaConstructorReference)
                                && GUARDED.contains(access.getTargetOwner().getName())))
                .because("테스트 도메인 객체는 TradingFixtures의 aStrategy()·aStrategyCycle()·aCyclePosition()·anOrder()·anAccount()로 만든다")
                .check(testClasses);
    }
}
