package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.shared.kernel.Broker;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.internal.IssuedToken;
import com.kista.tradingcore.broker.adapter.out.internal.RecoveredToken;
import com.kista.tradingcore.broker.application.port.output.BrokerConnectionTestPort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.BrokerAccountVerification;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.BrokerPermissionDeniedException;
import com.kista.tradingcore.broker.domain.model.BrokerRateLimitException;
import com.kista.tradingcore.broker.domain.model.meritz.MeritzApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

// 메리츠 토큰 발급·연결 테스트 — OAuth는 RestClient 직접 사용(MeritzHttpClient → 이 클래스 의존이라 순환 회피)
@Slf4j
@Component
@RequiredArgsConstructor
class MeritzAuthApi implements BrokerConnectionTestPort {

    private static final DateTimeFormatter EXPIRY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"); // expires_date(KST)
    static final String CURRENCIES_PATH = "/accounts/v1/me/overseas/currencies"; // 외화잔고 — 연결 테스트용 조회

    private final RestClient meritzRestClient;          // baseUrl 고정 (MeritzConfig)
    private final ObjectMapper objectMapper;            // 응답 본문 파싱
    private final MeritzTokenCache tokenCache;          // appKey별 토큰 메모리 캐시와 발급 락
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    String getToken(BrokerAccountRef account) {
        requireCredentials(account.appKey(), account.secretKey()); // 캐시 키가 appKey라 빈 키는 캐시 앞에서 막는다
        return tokenCache.obtain(account.appKey(), account.secretKey(), () -> issue(account.appKey(), account.secretKey()));
    }

    RecoveredToken recoverToken(BrokerAccountRef account, String rejectedToken) {
        requireCredentials(account.appKey(), account.secretKey());
        return tokenCache.recover(account.appKey(), account.secretKey(), rejectedToken, () -> issue(account.appKey(), account.secretKey()));
    }

    // 만료는 expires_date(최초 발급 기준 절대시각)로 계산 — 재발급은 같은 토큰·같은 expires_date를 돌려주므로 expires_in(43200 고정)은 신뢰 불가.
    // expires_date가 없을 때만 expires_in으로 폴백하고, 둘 다 없으면 만료를 지어내지 않고 0초(= 캐시 안 함)로 넘긴다
    IssuedToken issue(String appKey, String secretKey) {
        Token token = issueToken(appKey, secretKey);
        long expiresInSeconds = token.expiresAt() == null
                ? 0
                : Duration.between(OffsetDateTime.now(clock), token.expiresAt()).getSeconds();
        return new IssuedToken(token.accessToken(), expiresInSeconds);
    }

    @Override
    public Broker supports() {
        return Broker.MERITZ;
    }

    @Override
    public void verifyCredentials(String appKey, String secretKey) {
        issueToken(appKey, secretKey); // 토큰 발급 성공 여부만 확인 — 캐시에 넣지 않는다
    }

    @Override
    public BrokerAccountVerification verifyAccount(String appKey, String secretKey, String accountNo) {
        // 메리츠는 앱키에 계좌가 종속 — accountNo 무시, 외화잔고 조회 성공으로 계좌 조회 권한 확인
        String token = issueToken(appKey, secretKey).accessToken();
        String body;
        try {
            body = meritzRestClient.get().uri(CURRENCIES_PATH)
                    .headers(h -> MeritzHttpClient.applyHeaders(h, token))
                    .exchange((req, res) -> MeritzHttpClient.readBody(res));
        } catch (RestClientException e) {
            throw new MeritzApiException(null, "Meritz 연결 테스트 조회 통신 실패", e, false);
        }
        MeritzResponse res = MeritzResponse.parse(objectMapper, body, "GET " + CURRENCIES_PATH);
        if (!res.success()) {
            log.debug("Meritz 연결 테스트 조회 실패: rsp_cd={}, msg={}", res.rspCd(), res.rspMsg());
            if (MeritzResponse.RATE_LIMITED.equals(res.rspCd())) throw new BrokerRateLimitException(); // 한도 초과는 키 오류가 아님
            throw MeritzResponse.PERMISSION_DENIED_CODES.contains(res.rspCd())
                    ? new BrokerPermissionDeniedException() : new BrokerCredentialException();
        }
        return new BrokerAccountVerification(null);
    }

    @Override
    public void verifyRegistered(String appKey, String secretKey, RegisteredAccount registered) {
        verifyAccount(appKey, secretKey, null); // 앱키에 계좌가 종속되고 계좌 식별자가 없어 같은 계좌인지 대조할 값이 없다
    }

    // POST /oauth2/token — 실패 코드는 error_code 또는 rsp_cd, HTTP 403/500 어느 쪽이든 본문으로 판정
    private Token issueToken(String appKey, String secretKey) {
        requireCredentials(appKey, secretKey);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", appKey);
        form.add("client_secret", secretKey);
        form.add("scope", "login");
        String body;
        try {
            body = meritzRestClient.post().uri("/oauth2/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .exchange((req, res) -> MeritzHttpClient.readBody(res));
        } catch (RestClientException e) {
            throw new MeritzApiException(null, "Meritz 토큰 발급 통신 실패", e, false);
        }
        JsonNode json;
        try {
            json = objectMapper.readTree(body == null ? "" : body);
        } catch (RuntimeException e) {
            json = null;
        }
        String accessToken = text(json, "access_token");
        if (accessToken != null) {
            return new Token(accessToken, expiresAt(json));
        }
        String code = text(json, "error_code") != null ? text(json, "error_code") : text(json, "rsp_cd");
        log.warn("Meritz 토큰 발급 실패: code={}", code); // 본문엔 토큰이 없지만 메시지 원문은 로그에 남기지 않는다
        if (MeritzResponse.INVALID_CLIENT.equals(code)) throw new BrokerCredentialException();
        throw new MeritzApiException(code, "Meritz 토큰 발급 실패: code=" + code, null, false);
    }

    private static void requireCredentials(String appKey, String secretKey) {
        if (appKey == null || appKey.isBlank() || secretKey == null || secretKey.isBlank()) throw new BrokerCredentialException();
    }

    // 토큰 만료 시각 — expires_date(KST 절대시각, 스펙 밖 필드지만 실측 응답에 있음) 우선, 없으면 expires_in(초) 폴백, 둘 다 없으면 null
    // expires_in 폴백은 재발급이 같은 토큰·같은 만료일을 돌려주는 메리츠에선 실제보다 길게 잡힐 수 있다 — 그 차이는 401 → 재발급 복구가 흡수한다
    private OffsetDateTime expiresAt(JsonNode json) {
        String expiresDate = text(json, "expires_date");
        if (expiresDate != null) {
            try {
                return LocalDateTime.parse(expiresDate, EXPIRY_FORMAT).atZone(TimeZones.KST).toOffsetDateTime();
            } catch (DateTimeParseException e) {
                // 만료일 형식 이상 — 발송 전 단계 실패로 분류되도록 MeritzApiException으로 감싼다
                throw new MeritzApiException(null, "Meritz 토큰 만료일 해석 불가", e, false);
            }
        }
        Long expiresIn = positiveLong(text(json, "expires_in"));
        if (expiresIn != null) {
            log.warn("Meritz 토큰 응답에 expires_date 없음 — expires_in={}초로 만료 계산", expiresIn);
            return OffsetDateTime.now(clock).plusSeconds(expiresIn);
        }
        log.warn("Meritz 토큰 응답에 만료 정보(expires_date·expires_in) 없음 — 토큰을 캐시하지 않는다");
        return null;
    }

    private static Long positiveLong(String value) {
        if (value == null) return null;
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String text(JsonNode json, String field) {
        if (json == null) return null;
        JsonNode node = json.get(field);
        return node == null || node.isNull() || node.asString().isEmpty() ? null : node.asString();
    }

    private record Token(String accessToken, OffsetDateTime expiresAt) {} // expiresAt null = 만료 정보 없음(캐시 안 함)
}
