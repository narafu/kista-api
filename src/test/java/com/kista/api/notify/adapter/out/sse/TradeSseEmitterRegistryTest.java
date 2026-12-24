package com.kista.api.notify.adapter.out.sse;

import com.kista.shared.kernel.Currency;
import java.math.BigDecimal;
import java.time.Instant;
import tools.jackson.databind.ObjectMapper;
import com.kista.shared.contract.notify.TradeEventMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

@ExtendWith(MockitoExtension.class)
class TradeSseEmitterRegistryTest {

    private static final TradeEventMessage EVENT = TradeEventMessage.buy("SOXL", BigDecimal.valueOf(5), 22.5, 112.5, "테스트계좌", UUID.randomUUID(), UUID.randomUUID(), Currency.USD, Instant.EPOCH);

    TradeSseEmitterRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new TradeSseEmitterRegistry(new ObjectMapper());
    }

    @Test
    void 연결은_5분_뒤_끊겨_다시_연결할_때_토큰을_다시_본다() {
        assertThat(registry.connect(UUID.randomUUID()).getTimeout()).isEqualTo(5 * 60 * 1000L);
    }

    @Test
    void 여섯_번째_연결은_같은_사용자의_가장_오래된_연결만_닫는다() {
        UUID userId = UUID.randomUUID();
        SseEmitter other = registry.connect(UUID.randomUUID());
        List<SseEmitter> five = IntStream.range(0, 5).mapToObj(_ -> registry.connect(userId)).toList();
        assertThat(five).allMatch(TradeSseEmitterRegistryTest::isOpen);

        SseEmitter sixth = registry.connect(userId);

        assertThat(isOpen(five.getFirst())).isFalse();
        assertThat(five.subList(1, 5)).allMatch(TradeSseEmitterRegistryTest::isOpen);
        assertThat(isOpen(sixth)).isTrue();
        assertThat(isOpen(other)).isTrue();
        assertThat(connectionsOf(userId)).containsExactly(five.get(1), five.get(2), five.get(3), five.get(4), sixth);
    }

    // 닫힌 연결은 send에서 IllegalStateException을 던진다 — 남은 연결은 그대로 받아야 한다
    @Test
    void 이미_닫힌_연결이_있어도_나머지_연결에_보내고_닫힌_것은_뺀다() {
        UUID userId = UUID.randomUUID();
        SseEmitter closed = registry.connect(userId);
        SseEmitter open = registry.connect(userId);
        closed.complete();

        assertThatCode(() -> registry.send(userId, EVENT)).doesNotThrowAnyException();

        assertThat(connectionsOf(userId)).containsExactly(open);
    }

    @Test
    void 마지막_연결이_빠진_사용자의_키는_지운다() {
        UUID userId = UUID.randomUUID();
        registry.connect(userId).complete();

        registry.send(userId, EVENT);

        assertThat(emitters()).doesNotContainKey(userId);
    }

    @Test
    void 동시에_연결해도_사용자당_5개를_넘지_않는다() throws Exception {
        UUID userId = UUID.randomUUID();
        List<SseEmitter> all;
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            all = executor.invokeAll(Collections.nCopies(200, (Callable<SseEmitter>) () -> registry.connect(userId)))
                    .stream().map(Future::resultNow).toList();
        }
        assertThat(connectionsOf(userId)).hasSize(5);
        assertThat(all.stream().filter(TradeSseEmitterRegistryTest::isOpen)).hasSize(5);
    }

    @Test
    void 전체_닫기는_그_사용자의_연결만_모두_닫는다() {
        UUID userId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        List<SseEmitter> mine = List.of(registry.connect(userId), registry.connect(userId));
        SseEmitter other = registry.connect(otherId);

        registry.closeAll(userId);

        assertThat(mine).noneMatch(TradeSseEmitterRegistryTest::isOpen);
        assertThat(emitters()).doesNotContainKey(userId);
        assertThat(isOpen(other)).isTrue();
        assertThat(connectionsOf(otherId)).containsExactly(other);
    }

    // 커밋 뒤에 불리므로 예외가 나가면 이미 끝난 로그아웃이 500이 된다
    @Test
    void 한_연결을_닫다_실패해도_나머지를_닫고_예외를_내지_않는다() {
        UUID userId = UUID.randomUUID();
        SseEmitter broken = new SseEmitter() {
            @Override
            public void complete() {
                throw new NullPointerException("request already gone");
            }
        };
        SseEmitter open = registry.connect(userId);
        emitters().put(userId, List.of(broken, open));

        assertThatCode(() -> registry.closeAll(userId)).doesNotThrowAnyException();

        assertThat(isOpen(open)).isFalse();
    }

    @Test
    void 연결이_없는_사용자를_닫아도_예외가_없다() {
        assertThatCode(() -> registry.closeAll(UUID.randomUUID())).doesNotThrowAnyException();
    }

    // 콜백은 MVC가 요청에 붙인 뒤에만 불린다
    @Test
    void 요청이_끝나면_전송을_기다리지_않고_목록에서_뺀다() throws Exception {
        UUID userId = UUID.randomUUID();
        MvcResult result = standaloneSetup(new StreamController(registry, userId)).build()
                .perform(get("/stream")).andExpect(request().asyncStarted()).andReturn();
        assertThat(connectionsOf(userId)).hasSize(1);

        result.getRequest().getAsyncContext().complete();

        assertThat(emitters()).doesNotContainKey(userId);
    }

    @RestController
    record StreamController(TradeSseEmitterRegistry registry, UUID userId) {
        @GetMapping("/stream")
        SseEmitter stream() {
            return registry.connect(userId);
        }
    }

    private static boolean isOpen(SseEmitter emitter) {
        try {
            emitter.send(SseEmitter.event().comment("probe"));
            return true;
        } catch (IllegalStateException | IOException _) {
            return false;
        }
    }

    private List<SseEmitter> connectionsOf(UUID userId) {
        return emitters().get(userId);
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, List<SseEmitter>> emitters() {
        return (Map<UUID, List<SseEmitter>>) ReflectionTestUtils.getField(registry, "emitters");
    }

    @Test
    void connect_sends_initial_ping() {
        UUID userId = UUID.randomUUID();
        assertThatCode(() -> registry.connect(userId)).doesNotThrowAnyException();
    }

    @Test
    void send_to_unknown_user_is_safe() {
        UUID userId = UUID.randomUUID(); // 연결 없는 사용자
        TradeEventMessage event = TradeEventMessage.buy("SOXL", BigDecimal.valueOf(5), 22.5, 112.5, "테스트계좌", UUID.randomUUID(), UUID.randomUUID(), Currency.USD, Instant.EPOCH);
        assertThatCode(() -> registry.send(userId, event)).doesNotThrowAnyException();
    }

    @Test
    void send_to_connected_user_sends_event() {
        UUID userId = UUID.randomUUID();
        registry.connect(userId);
        TradeEventMessage event = TradeEventMessage.sell("SOXL", BigDecimal.valueOf(5), 23.0, 115.0, "테스트계좌", UUID.randomUUID(), UUID.randomUUID(), Currency.USD, Instant.EPOCH);
        assertThatCode(() -> registry.send(userId, event)).doesNotThrowAnyException();
    }
}
