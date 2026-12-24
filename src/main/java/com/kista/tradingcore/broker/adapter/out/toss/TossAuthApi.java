package com.kista.tradingcore.broker.adapter.out.toss;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.tradingcore.broker.adapter.out.internal.IssuedToken;
import com.kista.tradingcore.broker.adapter.out.internal.RecoveredToken;
import com.kista.tradingcore.broker.domain.model.BrokerAccountVerification;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.BrokerRateLimitException;
import com.kista.tradingcore.broker.domain.model.toss.TossApiException;
import com.kista.tradingcore.broker.application.port.output.BrokerConnectionTestPort;
import com.kista.shared.kernel.Broker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

// BrokerConnectionTestPort 구현체 — getToken/recover* 는 TossHttpClient에 직접 주입되는 구체 메서드
// OAuth form-encoded 호출 — tossRestClient 직접 사용 (TossHttpClient 순환 의존 회피)
@Slf4j
@Component
@RequiredArgsConstructor
class TossAuthApi implements BrokerConnectionTestPort {

    private final RestClient tossRestClient; // baseUrl은 TossConfig가 빈 생성 시점에 고정 — 여기선 상대 경로만 다룬다
    private final TossTokenCache tokenCache; // client_id 키 메모리 토큰 캐시

    // ── 토큰 발급 / 401 복구 — TossHttpClient가 구체 타입으로 직접 주입 ─────────────

    public String getToken(UUID accountId, String clientId, String clientSecret) {
        return tokenCache.obtain(
                clientId,
                () -> issueAccountToken(accountId, clientId, clientSecret));
    }

    private IssuedToken issueAccountToken(
            UUID accountId, String clientId, String clientSecret) {
        log.info("[accountId={}] Toss 토큰 신규 발급", accountId);
        TokenResponse response = issueOAuthToken(clientId, clientSecret);
        return new IssuedToken(response.accessToken(), response.expiresIn());
    }

    // forceReissue=true — 동일 rejectedAccessToken이 반복 거절된 경우, 최근 발급 보호 재사용을 건너뛰고 실제 재발급을 강제한다
    public RecoveredToken recoverToken(
            UUID accountId, String clientId, String clientSecret, String rejectedAccessToken, boolean forceReissue) {
        return tokenCache.recover(
                clientId,
                rejectedAccessToken,
                () -> issueAccountToken(accountId, clientId, clientSecret),
                forceReissue);
    }

    // ── BrokerConnectionTestPort ───────────────────────────────────────────────

    @Override
    public Broker supports() {
        return Broker.TOSS;
    }

    @Override
    public BrokerAccountVerification verifyAccount(String appKey, String secretKey, String accountNo) {
        // 이 키의 계좌 목록에서 입력한 번호의 계좌를 찾는다 — 주문은 여기서 고른 accountSeq로 나간다
        List<AccountItem> matched = fetchAccountsWithFreshToken(appKey, secretKey).stream()
                .filter(account -> accountNo == null || sameAccountNo(account.accountNo(), accountNo))
                .toList();
        // 가려진 번호가 둘 이상과 맞으면 어느 계좌인지 알 수 없다 — 아무거나 고르면 다른 계좌로 주문이 나간다
        if (matched.size() != 1) throw new IllegalArgumentException("입력한 계좌번호가 이 API 키의 토스 계좌와 다릅니다.");
        return new BrokerAccountVerification(String.valueOf(matched.getFirst().accountSeq()));
    }

    @Override
    public void verifyRegistered(String appKey, String secretKey, RegisteredAccount registered) {
        // accountSeq는 사용자마다 1부터 매긴 순번일 수 있어 그것만 보면 다른 사람의 키도 통과한다 — 계좌번호까지 같아야 한다
        // 번호를 대조하기 전에 틀린 번호로 등록한 계좌는 여기서 막히므로 계좌를 다시 등록해야 한다
        boolean owned = fetchAccountsWithFreshToken(appKey, secretKey).stream()
                .anyMatch(account -> String.valueOf(account.accountSeq()).equals(registered.brokerAccountCode())
                        && registered.accountNo() != null && sameAccountNo(account.accountNo(), registered.accountNo()));
        if (!owned) throw new IllegalArgumentException("등록된 계좌와 다른 계좌의 API 키입니다. 같은 계좌의 키라면 등록된 계좌번호가 맞는지 확인해 주세요.");
    }

    @Override
    public void verifyCredentials(String appKey, String secretKey) {
        // Toss는 자격증명 단독 검증 엔드포인트가 없어 accounts 조회로 검증
        fetchAccountsWithFreshToken(appKey, secretKey);
    }

    // 연결 테스트용 발급 — Toss는 같은 client_id로 재발급하면 운영 중인 토큰을 무효화하므로,
    // 이미 등록된 계좌의 키라면 진행 중인 배치의 다음 호출이 401이 된다. 발급한 토큰을 같은 client_id 캐시에 넣어
    // 다음 API 호출이 재발급 없이 이 토큰을 쓰게 한다(B7). 발급·저장은 캐시의 client_id 락 안에서 해
    // 배치의 401 복구가 그 사이 재발급해 검증 토큰을 무효화하지 못하게 하고, 계좌 조회는 락 밖에서 해
    // 배치가 검증의 외부 호출을 기다리지 않게 한다 → 이 키의 계좌 목록(1건 이상) 반환
    private List<AccountItem> fetchAccountsWithFreshToken(String clientId, String clientSecret) {
        return tokenCache.issueForVerification(
                clientId,
                () -> {
                    TokenResponse response = issueOAuthToken(clientId, clientSecret);
                    return new IssuedToken(response.accessToken(), response.expiresIn());
                },
                this::fetchAccounts);
    }

    // ── private helpers ────────────────────────────────────────────────────────

    // Toss OAuth form-encoded 토큰 발급 (grant_type=client_credentials)
    private TokenResponse issueOAuthToken(String clientId, String clientSecret) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("grant_type", "client_credentials");
        body.add("client_id", clientId);
        body.add("client_secret", clientSecret);
        try {
            TokenResponse response = tossRestClient.post()
                    .uri("/oauth2/token")
                    .headers(h -> h.addAll(headers))
                    .body(body)
                    .retrieve()
                    .body(TokenResponse.class);
            if (response == null || response.accessToken() == null) {
                throw new TossApiException("Toss OAuth 응답에 토큰 없음", null); // 2xx라 키 거절이 아니다
            }
            return response;
        } catch (RestClientException e) {
            throw classified("OAuth 토큰 발급", e);
        }
    }

    // 숫자만 비교(하이픈 무시), '*'로 가린 자리는 건너뛴다
    private static boolean sameAccountNo(String fromToss, String entered) {
        if (fromToss == null) return false;
        String actual = fromToss.replace("-", "");
        String expected = entered.replace("-", "");
        if (actual.length() != expected.length()) return false;
        return IntStream.range(0, actual.length())
                .allMatch(i -> actual.charAt(i) == '*' || actual.charAt(i) == expected.charAt(i));
    }

    // GET /api/v1/accounts → 계좌 목록 (비어 있으면 자격증명 오류)
    private List<AccountItem> fetchAccounts(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + token);
        try {
            TossResult<List<AccountItem>> response = tossRestClient.get()
                    .uri("/api/v1/accounts")
                    .headers(h -> h.addAll(headers))
                    .retrieve()
                    .body(new ParameterizedTypeReference<TossResult<List<AccountItem>>>() {});
            List<AccountItem> accounts = response == null ? null : response.result();
            if (accounts == null || accounts.isEmpty()) {
                log.warn("Toss 계좌 목록 비어있음 — clientId 확인 필요");
                throw new BrokerCredentialException();
            }
            return accounts;
        } catch (RestClientException e) {
            throw classified("계좌 조회", e);
        }
    }

    // 인증 거절(400·401·403)만 자격증명 오류 — 일시 장애까지 자격증명 오류로 보면 삭제가 미체결 주문을 남긴 채 진행된다
    // (OrderCancelService는 자격증명 오류를 재시도로 풀리지 않는 실패로 본다)
    private static RuntimeException classified(String action, RestClientException e) {
        log.warn("Toss {} 실패: {}", action, e.getMessage());
        int status = e instanceof HttpClientErrorException h ? h.getStatusCode().value() : 0; // 0 = 5xx·통신 실패·해석 불가
        return switch (status) {
            case 400, 401, 403 -> new BrokerCredentialException();
            case 429 -> new BrokerRateLimitException();
            default -> new TossApiException("Toss " + action + " 실패: " + e.getMessage(), e);
        };
    }

    // ── 내부 응답 record ──────────────────────────────────────────────────────

    // package-private — TossAuthApiTest에서 직접 생성하여 stub에 사용
    record TokenResponse(
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("expires_in") long expiresIn    // 토큰 유효 초 (기본 86400)
    ) {}

    // package-private — TossAuthApiTest에서 직접 생성하여 stub에 사용
    record AccountItem(
        @JsonProperty("accountSeq") long accountSeq,   // 계좌 일련번호 — brokerAccountCode에 저장
        @JsonProperty("accountNo") String accountNo   // 계좌번호 (하이픈 없는 11자리)
    ) {}
}
