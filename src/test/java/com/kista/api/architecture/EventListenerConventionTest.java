package com.kista.api.architecture;

import com.kista.shared.platform.event.DurableEventListener;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import static com.tngtech.archunit.lang.conditions.ArchConditions.not;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;

// 커밋 뒤 리스너의 두 갈래(재시도하는 @DurableEventListener, 유실을 허용하는 알림)를 고정한다
class EventListenerConventionTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.kista");

    // 커밋 뒤 실행인데 트랜잭션 밖 발행을 버리는 리스너 — 행도 남지 않아 알림이 흔적 없이 사라진다
    private static final ArchCondition<JavaMethod> DROPS_WITHOUT_TRANSACTION =
            ArchCondition.from(DescribedPredicate.describe("drop events published outside a transaction", method -> {
                TransactionalEventListener listener = method.getAnnotationOfType(TransactionalEventListener.class);
                return listener.phase() == TransactionPhase.AFTER_COMMIT && !listener.fallbackExecution();
            }));

    @Test
    @DisplayName("registry-trigger-annotation은 DurableEventListener를 가리킨다 — 틀리면 기동은 되고 이벤트 발행이 모두 실패한다")
    void registry_trigger_annotation_must_point_to_durable_event_listener() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));

        assertThat(yaml.getObject()).containsEntry(
                "spring.modulith.events.registry-trigger-annotation", DurableEventListener.class.getName());
    }

    @Test
    @DisplayName("저장 트리거 리스너(adapter.in.event)는 @TransactionalEventListener를 직접 쓰지 않는다 — 실패해도 재시도되지 않는다")
    void storage_listeners_must_be_durable() {
        methods().that().areDeclaredInClassesThat().resideInAPackage("..adapter.in.event..")
                .should().notBeAnnotatedWith(TransactionalEventListener.class)
                .check(CLASSES);
    }

    @Test
    @DisplayName("재시도 리스너는 adapter.in.event에 둔다 — 알림에 붙이면 재기동 때 오래된 알림이 다시 간다")
    void durable_listeners_must_reside_in_event_adapter() {
        // UserFcmCleanupListener는 토큰 삭제(저장)지만 옮기면 listener_id가 바뀌어 그 자리에 둔다
        methods().that().areAnnotatedWith(DurableEventListener.class)
                .should().beDeclaredInClassesThat().resideInAPackage("..adapter.in.event..")
                .orShould().beDeclaredInClassesThat().haveSimpleName("UserFcmCleanupListener")
                .check(CLASSES);
    }

    @Test
    @DisplayName("알림 리스너는 fallbackExecution=true — 트랜잭션 밖에서 발행해도 버려지지 않는다")
    void after_commit_listeners_must_enable_fallback_execution() {
        methods().that().areAnnotatedWith(TransactionalEventListener.class)
                .should(not(DROPS_WITHOUT_TRANSACTION))
                .check(CLASSES);
    }
}
