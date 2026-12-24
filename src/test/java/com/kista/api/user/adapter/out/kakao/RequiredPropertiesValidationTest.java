package com.kista.api.user.adapter.out.kakao;

import com.kista.shared.platform.alpaca.AlpacaProperties;
import com.kista.shared.platform.internalapi.InternalApiProperties;
import com.kista.shared.platform.telegram.TelegramProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// 필수 환경변수 누락·빈값이 기동 실패로 이어지는지 검증 — deploy-role.sh grep 검사를 앱 기동 검증으로 대체한 근거.
// root user 모듈에 둔 이유: tradingcore는 platform.internalapi 참조가 금지돼 있고(RootPackageBoundaryTest),
// web 앱셸은 adapter.out(KakaoProperties) 의존이 금지돼 있다(HexagonalArchitectureTest)
class RequiredPropertiesValidationTest {

    // 정상 값 — 각 케이스는 하나만 빼거나 비운다
    private static final String[] VALID = {
            "telegram.bot-token=bot", "telegram.chat-id=1", "internal.api.token=t", "kakao.client-id=k",
            "alpaca.api-key=k", "alpaca.api-secret=s", "alpaca.base-url=https://a.test", "alpaca.data-base-url=https://d.test"};

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropsConfig.class);

    @Test
    void 모든_값이_있으면_기동한다() {
        runner.withPropertyValues(VALID).run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void 값이_비어_있으면_기동_실패한다() {
        for (String blank : new String[]{"internal.api.token=", "telegram.bot-token= ", "kakao.client-id=",
                "alpaca.api-key=", "alpaca.api-secret="}) {
            runner.withPropertyValues(VALID).withPropertyValues(blank)
                    .run(ctx -> assertThat(ctx).as(blank).hasFailed());
        }
    }

    @Test
    void 키가_없으면_기동_실패한다() {
        // VALID에서 telegram.chat-id만 뺀다 — 다른 키가 빠져 실패하는 것과 섞이지 않게
        runner.withPropertyValues(Arrays.stream(VALID).filter(p -> !p.startsWith("telegram.chat-id")).toArray(String[]::new))
                .run(ctx -> assertThat(ctx).getFailure().rootCause().hasMessageContaining("telegram"));
    }

    @Test
    void 환경변수가_없으면_yml_빈_기본값으로_바인딩돼_기동_실패한다() {
        // application.yml의 ${TELEGRAM_BOT_TOKEN:} — 빈 기본값이 없으면 "${...}" 문자열이 그대로 바인딩돼 @NotBlank를 통과한다
        // CI는 SPRING_PROFILES_ACTIVE=test로 돌아 test yml이 telegram 값을 채우므로, 존재하지 않는 프로파일로 덮어 기본 yml만 로드한다
        // 키를 하나씩 빼고 그 필드의 오류인지 본다
        Map.of("telegram.bot-token", "botToken", "telegram.chat-id", "chatId", "internal.api.token", "token",
                "kakao.client-id", "clientId", "alpaca.api-key", "apiKey", "alpaca.api-secret", "apiSecret").forEach((key, field) ->
                runner.withInitializer(new ConfigDataApplicationContextInitializer())
                        .withPropertyValues("spring.profiles.active=base-yml-only")
                        .withPropertyValues(Arrays.stream(VALID).filter(p -> !p.startsWith(key + "=")).toArray(String[]::new))
                        .run(ctx -> assertThat(ctx).as(key).getFailure().rootCause().hasMessageContaining("on field '" + field + "'")));
    }

    @Configuration
    @EnableConfigurationProperties({TelegramProperties.class, InternalApiProperties.class, KakaoProperties.class,
            AlpacaProperties.class})
    static class PropsConfig {
    }
}
