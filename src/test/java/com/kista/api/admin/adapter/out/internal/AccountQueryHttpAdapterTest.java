package com.kista.api.admin.adapter.out.internal;

import com.kista.shared.contract.account.AccountSummaryResponse;
import com.kista.shared.kernel.Broker;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import com.kista.api.admin.domain.model.AdminAccountQuery;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.InstantKeyset;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AccountQueryHttpAdapterTest {

    private MockWebServer server;
    private AccountQueryHttpAdapter adapter;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        RestClient client = RestClient.builder().baseUrl(server.url("/").toString()).build();
        adapter = new AccountQueryHttpAdapter(client);
    }

    @AfterEach
    void tearDown() throws IOException {
        server.close();
    }

    @Test
    void findAll_쿼리파라미터_없이_요청한다() throws InterruptedException {
        server.enqueue(new MockResponse.Builder()
                .code(200).addHeader("Content-Type", "application/json").body("[]").build());

        List<AccountSummaryResponse> result = adapter.findAll();

        assertThat(result).isEmpty();
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getTarget()).isEqualTo("/api/internal/accounts");
    }

    @Test
    void findPage_필터와_커서를_쿼리파라미터로_전달한다() throws InterruptedException {
        server.enqueue(new MockResponse.Builder()
                .code(200).addHeader("Content-Type", "application/json").body("[]").build());
        UUID userId = UUID.randomUUID();
        UUID cursorId = UUID.randomUUID();
        Instant cursorAt = Instant.parse("2026-01-20T01:02:03.123456Z");

        adapter.findPage(new AdminAccountQuery(userId, Broker.TOSS, StrategyType.INFINITE,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), new InstantKeyset(cursorAt, cursorId), 51));

        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getTarget()).contains("from=2026-01-01");
        assertThat(recorded.getTarget()).contains("to=2026-01-31");
        assertThat(recorded.getTarget()).contains("userId=" + userId).contains("broker=TOSS").contains("strategyType=INFINITE");
        assertThat(recorded.getTarget()).contains("cursorCreatedAt=2026-01-20T01:02:03.123456Z").contains("cursorId=" + cursorId);
        assertThat(recorded.getTarget()).contains("limit=51");
    }

    @Test
    void findPage_조건_없으면_쿼리파라미터_없이_요청한다() throws InterruptedException {
        server.enqueue(new MockResponse.Builder()
                .code(200).addHeader("Content-Type", "application/json").body("[]").build());

        adapter.findPage(new AdminAccountQuery(null, null, null, null, null, null, null));

        assertThat(server.takeRequest().getTarget()).isEqualTo("/api/internal/accounts");
    }

    @Test
    void findAll_응답을_필드별로_역직렬화한다() {
        UUID id = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        server.enqueue(new MockResponse.Builder()
                .code(200).addHeader("Content-Type", "application/json")
                .body("""
                    [{"id":"%s","userId":"%s","accountNo":"74420614-01","broker":"TOSS","createdAt":"2026-07-01T00:00:00Z"}]
                    """.formatted(id, userId))
                .build());

        List<AccountSummaryResponse> result = adapter.findAll();

        assertThat(result).hasSize(1);
        AccountSummaryResponse view = result.getFirst();
        assertThat(view.id()).isEqualTo(id);
        assertThat(view.userId()).isEqualTo(userId);
        assertThat(view.accountNo()).isEqualTo("74420614-01");
        assertThat(view.broker()).isEqualTo(Broker.TOSS);
    }

    @Test
    void countAll_전체_계좌_수를_조회한다() throws InterruptedException {
        server.enqueue(new MockResponse.Builder()
                .code(200).addHeader("Content-Type", "application/json").body("7").build());

        long result = adapter.countAll();

        assertThat(result).isEqualTo(7L);
        RecordedRequest recorded = server.takeRequest();
        assertThat(recorded.getTarget()).isEqualTo("/api/internal/accounts/count");
    }
}
