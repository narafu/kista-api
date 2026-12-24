package com.kista.shared.platform.role;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EngineModulesTest {

    @Test
    void 엔진_모듈_패키지와_그_하위_클래스는_엔진이다() {
        assertThat(EngineModules.contains("com.kista.tradingcore.trading.adapter.in.web.StrategyController")).isTrue();
        assertThat(EngineModules.contains("com.kista.tradingcore.trading.adapter.out.notify.TradingAlertNotifier")).isTrue();
        assertThat(EngineModules.contains("com.kista.tradingcore.matching.Foo")).isTrue();
    }

    @Test
    void 엔진_아닌_모듈과_이름이_겹치는_형제_패키지는_엔진이_아니다() {
        assertThat(EngineModules.contains("com.kista.api.user.adapter.in.web.UserController")).isFalse();
        assertThat(EngineModules.contains("com.kista.api.notify.adapter.in.web.SseController")).isFalse();
        assertThat(EngineModules.contains("com.kista.shared.platform.web.ProblemDetailExceptionHandler")).isFalse();
        // 접두사만 같은 패키지(trading → tradingfoo)는 다른 패키지다
        assertThat(EngineModules.contains("com.kista.tradingcore.tradingfoo.Bar")).isFalse();
    }

    @Test
    void 목록은_중복_없이_패키지_이름만_담는다() {
        assertThat(EngineModules.PACKAGES).doesNotHaveDuplicates()
                .allMatch(p -> p.startsWith("com.kista.") && !p.endsWith("."));
    }
}
