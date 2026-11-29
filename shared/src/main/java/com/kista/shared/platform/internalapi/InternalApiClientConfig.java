package com.kista.shared.platform.internalapi;

import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.kista.shared.platform.web.ErrorCode;
import com.kista.shared.platform.web.ProblemDetailMappingContributor;
import com.kista.shared.platform.web.ProblemDetailMappings.Mapping;
import com.kista.shared.platform.web.ProblemResponder;
import lombok.extern.slf4j.Slf4j;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.Map;

import static com.kista.shared.platform.web.ProblemDetailMappings.problem;

// 내부 API를 "나가는" 프로세스(root)에만 존재하는 클라이언트 빈 — internal.api.base-url이 설정된 경우에만 등록된다.
// trading-core는 root를 호출하지 않으므로(프로세스 간 단방향 root→trading-core) base-url을 설정하지 않아 이 빈이 없다 —
// GradleModuleBoundaryTest가 trading-core→platform.internalapi 참조 자체를 금지한다.
// root의 InternalApiProperties(token @NotBlank) 등록도 이 조건에 묶이지만, base-url이 없으면 이 빈을 무조건 주입받는
// admin.adapter.out.internal.*HttpAdapter가 기동 실패하므로 토큰 검증이 조용히 빠지는 경로는 없다.
// trading-core는 PlatformAutoConfiguration의 @EnableConfigurationProperties로 같은 record를 등록해 토큰을 검증한다.
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "internal.api", name = "base-url")
@EnableConfigurationProperties(InternalApiProperties.class)
public class InternalApiClientConfig {

    // 커넥션/응답 타임아웃 — 미설정 시 hung 호출이 admin 요청 스레드를 무한 점유
    private static final Timeout CONNECT_TIMEOUT = Timeout.ofSeconds(3);
    private static final Timeout RESPONSE_TIMEOUT = Timeout.ofSeconds(10);

    // 쓰기 경로(trade-corrections 등) 전용 응답 타임아웃 — 이 엔드포인트들은 내부에서 브로커(Toss·Meritz)를
    // 동기 호출한다. 브로커 자체 타임아웃 상한(TossConfig: 3s+10s=13s)이 이미
    // 공용 RESPONSE_TIMEOUT(10s)과 같거나 넘어서, 내부 HTTP 호출이 브로커 호출이 끝나기 전에 먼저
    // 타임아웃되면 trading 쪽 @Transactional은 커밋되는데 admin 쪽은 예외로 떨어져 감사 로그
    // (auditLogPort.log)가 기록되지 않는 사고가 난다. 20s는 브로커 호출 1회 기준(Toss 상한 13s에 여유).
    // 끊긴 커넥션으로 응답을 영영 못 받는 잔여 위험도 타임아웃 값 조정으로는 없앨 수 없다.
    private static final Timeout WRITE_RESPONSE_TIMEOUT = Timeout.ofSeconds(20);

    @Bean
    public RestClient internalApiRestClient(InternalApiProperties props) {
        return buildClient(props, requestFactory(RESPONSE_TIMEOUT));
    }

    // 쓰기(trade-corrections 등) 전용 — 브로커 호출을 동기로 감싸는 쓰기 엔드포인트만 이 빈을 주입받는다
    @Bean
    public RestClient internalApiWriteRestClient(InternalApiProperties props) {
        return buildClient(props, requestFactory(WRITE_RESPONSE_TIMEOUT));
    }

    private RestClient buildClient(InternalApiProperties props, HttpComponentsClientHttpRequestFactory requestFactory) {
        if (props.baseUrl() == null || props.baseUrl().isBlank()) {
            throw new IllegalArgumentException("internal.api.base-url이 설정되지 않았습니다");
        }
        return RestClient.builder()
                .requestInterceptor(unreachableInterceptor())
                .baseUrl(props.baseUrl())
                .defaultHeader(InternalApiProperties.TOKEN_HEADER, props.token())
                .requestFactory(requestFactory)
                .build();
    }

    // httpclient5 기본 HttpClient는 DefaultHttpRequestRetryStrategy로 POST를 포함해 429 등에
    // 자동 재시도한다 — trade-correction처럼 실제 브로커 주문을 유발하는 쓰기 요청에는
    // idempotency 보장이 전혀 없어 위험하다(중복 취소·중복 주문·cycle_position 중복 반영). 여기서
    // 전면 비활성화 — 읽기 전용 어댑터들도 재시도를 원하지 않으므로 공용 빈에서 끄는 게 안전하다.
    private HttpComponentsClientHttpRequestFactory requestFactory(Timeout responseTimeout) {
        RequestConfig requestConfig = RequestConfig.custom()
                .setResponseTimeout(responseTimeout)
                .build();
        var httpClient = HttpClients.custom()
                .disableAutomaticRetries()
                // 연결 타임아웃은 RequestConfig 대신 커넥션 매니저의 ConnectionConfig로 설정(RequestConfig.setConnectTimeout deprecated)
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(CONNECT_TIMEOUT).build())
                        .build())
                .setDefaultRequestConfig(requestConfig)
                .build();
        return new HttpComponentsClientHttpRequestFactory(httpClient);
    }

    // 연결 단계 실패(ConnectException·UnknownHostException·hc5 ConnectTimeoutException)만 InternalApiUnreachableException으로 바꾼다.
    // 응답 타임아웃·요청 도중 reset은 요청이 도달했을 수 있어 그대로 둔다(재시도 안내가 쓰기 중복을 부른다)
    static ClientHttpRequestInterceptor unreachableInterceptor() {
        return (request, body, execution) -> {
            try {
                return execution.execute(request, body);
            } catch (ConnectException | UnknownHostException | ConnectTimeoutException e) {
                throw new InternalApiUnreachableException("내부 API 연결 실패: " + request.getURI().getPath(), e);
            }
        };
    }

    // 연결 실패를 Caddy handle_errors와 같은 503 ENGINE_RESTARTING으로 응답한다(오류 보고 없음)
    @Bean
    public ProblemDetailMappingContributor internalApiProblemDetails() {
        return new ProblemDetailMappingContributor() {
            @Override
            public Map<Class<? extends Exception>, Mapping> mappings() {
                return Map.of();
            }

            @Override
            public Map<Class<? extends Exception>, ProblemResponder> responders() {
                return Map.of(InternalApiUnreachableException.class, (ex, reporter) -> engineRestarting(ex));
            }
        };
    }

    static ResponseEntity<ProblemDetail> engineRestarting(Exception ex) {
        log.warn("{}", ex.getMessage());
        ProblemDetail detail = problem(HttpStatus.SERVICE_UNAVAILABLE, "Engine Restarting",
                "매매 서버를 재시작하는 중입니다. 잠시 후 다시 시도해 주세요.", ErrorCode.ENGINE_RESTARTING);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "30")
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(detail);
    }
}
