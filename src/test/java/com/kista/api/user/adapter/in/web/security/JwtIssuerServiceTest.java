package com.kista.api.user.adapter.in.web.security;

import com.kista.api.user.domain.model.UserStatus;

import com.kista.shared.platform.time.TimeZones;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import java.time.Clock;
import com.kista.shared.platform.security.JwtDecoderConfig;
import com.kista.api.user.domain.auth.TokenConstants;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import com.kista.api.user.domain.model.ConsentKind;
import com.kista.api.user.domain.model.ConsentRequirement;
import com.kista.api.user.domain.model.UserRole;

// 테스트용 EC P-256 JWK (비공개키 포함) — 프로덕션 키와 무관
@ExtendWith(SpringExtension.class)
@Execution(ExecutionMode.SAME_THREAD) // 병렬이면 다른 테스트의 트랜잭션을 물려받은 스레드에서 돌아 "Cannot start new transaction"으로 가끔 실패한다
@Import({JwtIssuerService.class, JwtIssuerServiceTest.RealClockConfig.class})
@TestPropertySource(properties = {
    "jwt.signing-key={\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU\",\"y\":\"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0\",\"d\":\"jpsQnnGQmL-YBIffH1136cspYG6-0iY7X1fCE9-E9LI\",\"use\":\"sig\",\"alg\":\"ES256\",\"kid\":\"test-key-1\"}"
})
@DisplayName("JwtIssuerService — ES256 JWT 발급 테스트")
class JwtIssuerServiceTest {

    // 검증용 공개키만 포함한 JWK (비공개키 d 필드 없음)
    private static final String PUBLIC_JWK = "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU\",\"y\":\"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0\"}";

    // 발급 토큰을 실시간 JwtDecoder가 검증하므로 고정 시각이 아니라 실제 시계를 쓴다
    @TestConfiguration
    static class RealClockConfig {
        @Bean
        Clock clock() {
            return Clock.system(TimeZones.KST);
        }
    }

    @Autowired
    JwtIssuerService jwtIssuerService;

    @Test
    @DisplayName("issue() — null이 아닌 비어있지 않은 토큰 반환")
    void issue_returns_non_null_token() {
        String token = jwtIssuerService.issue(UUID.randomUUID(), UserRole.USER, UserStatus.ACTIVE, null);

        assertThat(token).isNotNull().isNotBlank();
    }

    @Test
    @DisplayName("issue() — header.payload.signature 세 파트로 구성")
    void issue_token_has_three_parts() {
        String token = jwtIssuerService.issue(UUID.randomUUID(), UserRole.USER, UserStatus.ACTIVE, null);

        assertThat(token.split("\\.")).hasSize(3);
    }

    @Test
    @DisplayName("issue() USER — subject가 userId, role 클레임이 USER")
    void issue_user_token_subject_and_role_claim() throws Exception {
        UUID userId = UUID.randomUUID();

        String token = jwtIssuerService.issue(userId, UserRole.USER, UserStatus.ACTIVE, null);

        // Nimbus 직접 파싱: EC 공개키 검증 (NimbusJwtDecoder.withPublicKey()는 RSA 전용)
        JWTClaimsSet claims = verifyAndExtractClaims(token);

        assertThat(claims.getSubject()).isEqualTo(userId.toString());
        assertThat(claims.getStringClaim("role")).isEqualTo("USER");
        assertThat(claims.getStringClaim("status")).isEqualTo("ACTIVE"); // 상태 클레임
    }

    @Test
    @DisplayName("issue() ADMIN — role 클레임이 ADMIN")
    void issue_admin_token_has_admin_role() throws Exception {
        UUID userId = UUID.randomUUID();

        String token = jwtIssuerService.issue(userId, UserRole.ADMIN, UserStatus.ACTIVE, null);

        JWTClaimsSet claims = verifyAndExtractClaims(token);

        assertThat(claims.getStringClaim("role")).isEqualTo("ADMIN");
    }

    // 동의가 필요 없는 토큰에는 클레임이 없다 — JwtAuthFilter가 클레임 유무로 판정한다
    @Test
    @DisplayName("issue() — 동의 클레임은 필요할 때만, 기한은 epoch 초")
    void issue_consent_claims_only_when_required() throws Exception {
        Instant dueAt = Instant.parse("2027-03-30T15:00:00Z");
        JWTClaimsSet none = verifyAndExtractClaims(jwtIssuerService.issue(UUID.randomUUID(), UserRole.USER, UserStatus.ACTIVE, null));
        JWTClaimsSet signup = verifyAndExtractClaims(jwtIssuerService.issue(UUID.randomUUID(), UserRole.USER, UserStatus.PENDING,
                new ConsentRequirement(ConsentKind.SIGNUP, "v1", List.of(), null)));
        JWTClaimsSet existing = verifyAndExtractClaims(jwtIssuerService.issue(UUID.randomUUID(), UserRole.USER, UserStatus.ACTIVE,
                new ConsentRequirement(ConsentKind.EXISTING, "v1", List.of(), dueAt)));

        assertThat(none.getClaims()).doesNotContainKeys("consent", "consentDueAt");
        assertThat(signup.getStringClaim("consent")).isEqualTo("SIGNUP");
        assertThat(signup.getClaims()).doesNotContainKey("consentDueAt");
        assertThat(existing.getStringClaim("consent")).isEqualTo("EXISTING");
        assertThat(existing.getLongClaim("consentDueAt")).isEqualTo(dueAt.getEpochSecond());
    }

    @Test
    @DisplayName("expiresInSeconds() — AT_TTL(1시간, 3600초) 반환")
    void expiresInSeconds_returns_3600() {
        assertThat(jwtIssuerService.expiresInSeconds()).isEqualTo(3600);
    }

    @Test
    @DisplayName("무효화 표시는 AT보다 오래 남는다 — 먼저 사라지면 탈퇴·반려한 사용자의 옛 AT가 되살아난다")
    void revocation_outlives_access_token() {
        assertThat(TokenConstants.REVOCATION_TTL).isGreaterThanOrEqualTo(TokenConstants.AT_TTL);
    }

    @Test
    @DisplayName("issue() — 헤더에 kid 없음(jjwt 시절 발급 토큰과 동일한 헤더 shape) + 알고리즘 ES256")
    void issue_token_header_has_no_kid() throws Exception {
        String token = jwtIssuerService.issue(UUID.randomUUID(), UserRole.USER, UserStatus.ACTIVE, null);

        var header = SignedJWT.parse(token).getHeader();
        assertThat(header.getKeyID()).isNull();
        assertThat(header.getAlgorithm()).isEqualTo(JWSAlgorithm.ES256);
    }

    @Test
    @DisplayName("issue() — jti 발급 + exp-iat 간격이 AT_TTL과 일치")
    void issue_token_has_jti_and_correct_ttl() throws Exception {
        String token = jwtIssuerService.issue(UUID.randomUUID(), UserRole.USER, UserStatus.ACTIVE, null);

        JWTClaimsSet claims = verifyAndExtractClaims(token);

        assertThat(claims.getJWTID()).isNotBlank();
        long ttlSeconds = (claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()) / 1000;
        assertThat(ttlSeconds).isEqualTo(TokenConstants.AT_TTL.toSeconds());
    }

    @Test
    @DisplayName("issue() — 실제 JwtDecoderConfig(kid 포함 signing key로 구성)로도 검증 성공")
    void issue_token_verifiable_by_real_jwt_decoder_config() throws Exception {
        // 운영과 동일한 방식: JwtDecoderConfig는 signingJwk(kid 포함)에서 공개키만 추출해 JWKSet 구성
        String signingJwk = "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU\",\"y\":\"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0\",\"d\":\"jpsQnnGQmL-YBIffH1136cspYG6-0iY7X1fCE9-E9LI\",\"use\":\"sig\",\"alg\":\"ES256\",\"kid\":\"test-key-1\"}";
        JwtDecoder realDecoder = new JwtDecoderConfig().jwtDecoder(signingJwk);
        UUID userId = UUID.randomUUID();

        String token = jwtIssuerService.issue(userId, UserRole.ADMIN, UserStatus.ACTIVE, null);
        Jwt decoded = realDecoder.decode(token); // JwtAuthFilter가 실제로 거치는 것과 동일한 디코더

        assertThat(decoded.getSubject()).isEqualTo(userId.toString());
        assertThat(decoded.getClaimAsString("role")).isEqualTo("ADMIN");
    }

    // 공개키로 ES256 서명 검증 후 클레임 반환
    private JWTClaimsSet verifyAndExtractClaims(String token) throws Exception {
        ECKey ecKey = ECKey.parse(PUBLIC_JWK);
        ImmutableJWKSet<SecurityContext> jwkSource = new ImmutableJWKSet<>(new JWKSet(ecKey));

        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256, jwkSource));

        return processor.process(SignedJWT.parse(token), null);
    }
}
