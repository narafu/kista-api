package com.kista.api.user.config;

import com.kista.api.user.config.TermsProperties.Version;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TermsPropertiesTest {

    private static final Instant T1 = Instant.parse("2027-02-28T15:00:00Z");
    private static final Instant T2 = Instant.parse("2027-08-31T15:00:00Z");

    @Test
    void 버전이_없으면_꺼진다() {
        TermsProperties terms = bind(Map.of("terms.grace-period", "30d"));

        assertThat(terms.versions()).isEmpty();
        assertThat(terms.gracePeriod()).isEqualTo(Duration.ofDays(30));
        assertThat(terms.currentVersion(T2)).isNull();
    }

    // application.yml 주석에 적은 형식(+09:00) 그대로 읽히는지 — 못 읽으면 시행하는 배포에서 기동이 실패한다
    @Test
    void 시행_시각은_KST_오프셋으로_적을_수_있다() {
        TermsProperties terms = bind(Map.of(
                "terms.versions[0].version", "2027-03-01",
                "terms.versions[0].effective-at", "2027-03-01T00:00:00+09:00"));

        assertThat(terms.versions()).containsExactly(new Version("2027-03-01", T1));
    }

    @Test
    void 시행_시각부터_현재_버전이_된다() {
        TermsProperties terms = new TermsProperties(List.of(new Version("v1", T1), new Version("v2", T2)), Duration.ofDays(30));

        assertThat(terms.currentVersion(T1.minusSeconds(1))).isNull();
        assertThat(terms.currentVersion(T1)).isEqualTo("v1");
        assertThat(terms.currentVersion(T2.minusSeconds(1))).isEqualTo("v1");
        assertThat(terms.currentVersion(T2)).isEqualTo("v2");
    }

    @Test
    void 잘못된_목록은_거절한다() {
        assertRejected(new Version("v2", T2), new Version("v1", T1)); // 순서 뒤바뀜
        assertRejected(new Version("v1", T1), new Version("v2", T1)); // 같은 시각
        assertRejected(new Version("v1", T1), new Version("v1", T2)); // 같은 이름
        assertRejected(new Version(" ", T1));
        assertRejected(new Version("v".repeat(21), T1)); // DB 열 길이 초과
        assertRejected(new Version("v1", null));
    }

    private static void assertRejected(Version... versions) {
        assertThatThrownBy(() -> new TermsProperties(List.of(versions), Duration.ofDays(30))).isInstanceOf(IllegalArgumentException.class);
    }

    private static TermsProperties bind(Map<String, String> properties) {
        return new Binder(List.of(new MapConfigurationPropertySource(properties)), null,
                org.springframework.boot.convert.ApplicationConversionService.getSharedInstance())
                .bindOrCreate("terms", TermsProperties.class);
    }
}
