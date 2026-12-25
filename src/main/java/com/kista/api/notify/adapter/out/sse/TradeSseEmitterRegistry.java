package com.kista.api.notify.adapter.out.sse;

import tools.jackson.databind.ObjectMapper;
import com.kista.shared.contract.notify.TradeEventMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// 매매 알림 SSE emitter 레지스트리 — status SSE와 분리된 Map으로 관리
@Slf4j
@Component
@RequiredArgsConstructor
public class TradeSseEmitterRegistry {

    private static final long TIMEOUT_MS = 5 * 60 * 1000L; // 연결 유지 시간 — 끊기면 kista-ui가 다시 연결하고 그때 토큰을 다시 본다
    private static final int MAX_CONNECTIONS_PER_USER = 5;  // 사용자당 동시 연결(탭·기기) 상한

    private final Map<UUID, List<SseEmitter>> emitters = new ConcurrentHashMap<>(); // 값은 오래된 순 불변 목록 — 바꿀 때 통째로 교체한다
    private final ObjectMapper objectMapper; // Spring Boot 자동 등록 빈

    // 상한을 넘으면 같은 사용자의 가장 오래된 연결을 닫는다.
    // ponytail: 브라우저가 이미 닫은 연결도 다음 전송이나 타임아웃까지 자리를 차지해 살아 있는 탭이 먼저 밀릴 수 있다(재연결로 회복). 잦으면 주기 전송으로 걸러 낸다
    public SseEmitter connect(UUID userId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);

        // 연결 해제 시 emitter 제거
        Runnable cleanup = () -> remove(userId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(_ -> cleanup.run());

        List<SseEmitter> evicted = new ArrayList<>();
        emitters.compute(userId, (_, current) -> {
            List<SseEmitter> next = new ArrayList<>(current == null ? List.of() : current);
            next.add(emitter);
            while (next.size() > MAX_CONNECTIONS_PER_USER) evicted.add(next.removeFirst());
            return List.copyOf(next);
        });
        // 전송은 맵 잠금 밖에서 한다 — 느린 연결이 다른 사용자의 연결을 막지 않게
        evicted.forEach(oldest -> {
            // 밀려난 화면이 이유를 알고 재연결을 늦출 수 있게 replaced를 먼저 보낸다(모르는 ui는 무시하고 바로 다시 연결한다)
            trySend(oldest, SseEmitter.event().name("replaced").data("connection-limit"));
            oldest.complete();
        });

        // 초기 연결 확인 ping
        if (!trySend(emitter, SseEmitter.event().name("ping").data("connected"))) {
            log.warn("[userId={}] Trade SSE initial ping failed", userId);
        }
        return emitter;
    }

    // 특정 사용자에게 매매 이벤트 전송
    public void send(UUID userId, TradeEventMessage event) {
        List<SseEmitter> userEmitters = emitters.get(userId);
        if (userEmitters == null) return;

        String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (Exception e) {
            log.error("Trade SSE serialize error", e);
            return;
        }

        // 전송 실패한 emitter는 즉시 제거
        for (SseEmitter emitter : userEmitters) {
            if (!trySend(emitter, SseEmitter.event().name("trade").data(payload))) remove(userId, emitter);
        }
    }

    // 세션이 끝난 사용자의 연결을 모두 닫는다. 연결이 기기를 구분하지 않아 다른 기기도 끊기지만, 토큰이 유효한 기기는 스스로 다시 연결한다
    // ponytail: 전송이 막힌 느린 연결이 있으면 그 전송이 끝날 때까지 기다린다. 로그아웃이 늦어지면 닫기를 별도 스레드로 옮긴다
    public void closeAll(UUID userId) {
        List<SseEmitter> removed = emitters.remove(userId);
        if (removed == null) return;
        for (SseEmitter emitter : removed) {
            try {
                emitter.complete();
            } catch (RuntimeException e) { // 이미 끝난 요청 등 — 커밋 뒤에 불리므로 예외를 내보내지 않고 나머지를 계속 닫는다
                log.warn("[userId={}] 체결 스트림 닫기 실패: {}", userId, e.getMessage());
            }
        }
    }

    // 남은 연결이 없으면 사용자 키도 지운다
    private void remove(UUID userId, SseEmitter emitter) {
        emitters.computeIfPresent(userId, (_, current) -> {
            List<SseEmitter> next = current.stream().filter(e -> e != emitter).toList();
            return next.isEmpty() ? null : next;
        });
    }

    // 끊긴 연결은 IOException, 이미 닫힌 연결은 IllegalStateException — 한 연결의 실패가 나머지 전송을 막지 않게 false로 돌려준다
    private static boolean trySend(SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
            return true;
        } catch (IOException | IllegalStateException _) {
            return false;
        }
    }
}
