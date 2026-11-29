package com.kista.api.admin.adapter.in.telegram;

import com.kista.api.admin.domain.model.PortfolioCurrentResponse;
import com.kista.api.admin.domain.model.PortfolioOrderResponse;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.Quantities;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.api.admin.application.service.AdminService;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.domain.model.User;
import com.kista.tradingcore.stats.application.service.PortfolioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
class TelegramBotService {

    private static final String NOT_LINKED_MSG = "텔레그램 Chat ID가 계정과 연결되지 않았습니다.";

    private final TelegramHttpClient telegramHttpClient;
    private final TelegramProperties props;            // 관리자 봇 토큰
    private final PortfolioService portfolioService; // 포트폴리오 조회(읽기 전용, 직접 호출)
    private final UserService userService; // /status, /history 조회 전용
    private final AdminService adminService; // 인라인 버튼 승인/거절 + 감사 로그
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    void handle(TelegramUpdate update) {
        // 인라인 버튼 클릭(callback_query) 처리 — message가 null이므로 별도 분기 필수
        if (update.callbackQuery() != null) {
            handleCallbackQuery(update.callbackQuery());
            return;
        }
        if (update.message() == null || update.message().text() == null) return;
        long chatId = update.message().chat().id();
        String text = update.message().text().trim();

        if (isUnauthorized(chatId)) {
            log.warn("Unauthorized webhook from chatId={}", chatId);
            return;
        }

        String reply = handleIdle(text);
        if (reply != null) {
            telegramHttpClient.sendMessage(String.valueOf(chatId), reply, props.botToken());
        }
    }

    private void handleCallbackQuery(TelegramUpdate.CallbackQuery callbackQuery) {
        // 버튼 로딩 스피너 즉시 해제
        telegramHttpClient.answerCallbackQuery(callbackQuery.id(), props.botToken());

        long chatId = callbackQuery.message().chat().id();
        if (isUnauthorized(chatId)) {
            log.warn("Unauthorized callback_query from chatId={}", chatId);
            return;
        }

        String data = callbackQuery.data();
        String[] parts = data != null ? data.split(":") : new String[0];
        if (parts.length != 2) {
            log.warn("알 수 없는 callback_data: {}", data);
            return;
        }

        String action = parts[0];
        UUID targetUserId;
        try {
            targetUserId = UUID.fromString(parts[1]);
        } catch (IllegalArgumentException _) {
            log.warn("callback_data UUID 파싱 실패: {}", data);
            return;
        }

        String reply;
        try {
            reply = switch (action) {
                case "approve" -> {
                    adminService.approveUserByTelegram(String.valueOf(chatId), targetUserId);
                    yield "✅ 승인 완료: " + targetUserId;
                }
                case "reject" -> {
                    adminService.rejectUserByTelegram(String.valueOf(chatId), targetUserId);
                    yield "❌ 거절 완료: " + targetUserId;
                }
                default -> {
                    log.warn("알 수 없는 callback action: {}", action);
                    yield null;
                }
            };
        } catch (User.AlreadyActiveException _) {
            // 버튼 중복 클릭·웹에서 먼저 승인 — webhook은 200으로 끝내고(재전송 방지) 안내만 보낸다
            reply = "ℹ️ 이미 승인된 사용자입니다: " + targetUserId;
        }

        if (reply != null) {
            telegramHttpClient.sendMessage(String.valueOf(chatId), reply, props.botToken());
        }
    }

    private String handleIdle(String text) {
        String cmd = text.split("\\s+")[0].toLowerCase();
        return switch (cmd) {
            case "/start", "/help" -> """
                    사용 가능한 명령어:
                    /status — 최신 포트폴리오 현황
                    /history [days] — 거래 내역 (기본 7일)""";
            case "/status" -> buildStatusMessage();
            case "/history" -> buildHistoryMessage(parseHistoryDays(text));
            // V2: 수동 실행은 스케줄러(화~토)가 자동 처리
            case "/run" -> "V2에서는 스케줄러(화~토)가 자동 실행합니다. 계좌 전략은 앱에서 설정하세요.";
            default -> "알 수 없는 명령어입니다. /help 를 입력하세요.";
        };
    }

    private String buildStatusMessage() {
        // adminChatId로 사용자 UUID 조회 — 미설정이면 데이터 없음 메시지
        return userService.findUserIdByTelegramChatId(adminChatId())
                .map(userId -> {
                    List<PortfolioCurrentResponse> list = portfolioService.getCurrent(userId).stream()
                            .map(PortfolioCurrentResponse::from).toList();
                    if (list.isEmpty()) return "포트폴리오 데이터가 없습니다.";
                    // 전략마다 블록 하나 — 블록 사이 빈 줄
                    return list.stream().map(this::statusBlock).collect(Collectors.joining("\n\n"));
                })
                .orElse(NOT_LINKED_MSG);
    }

    // 전략 1개의 현황 블록 — 금액은 계좌 통화로 표기
    private String statusBlock(PortfolioCurrentResponse s) {
        Currency c = s.currency();
        // closingPrice가 null이면 평가액 0으로 처리
        BigDecimal marketValue = s.closingPrice() != null ? s.closingPrice().multiply(s.holdings()) : BigDecimal.ZERO;
        BigDecimal deposit = s.deposit() != null ? s.deposit() : BigDecimal.ZERO;
        BigDecimal avgPrice = s.avgPrice() != null ? s.avgPrice() : BigDecimal.ZERO;
        return "<b>%s %s</b>%n보유: %s%n평단: %s%n평가액: %s%n예수금: %s%n총자산: %s".formatted(
                s.strategyType(), s.ticker(), Quantities.normalize(s.holdings()).toPlainString(),
                c.format(avgPrice), c.format(marketValue), c.format(deposit), c.format(marketValue.add(deposit)));
    }

    private String buildHistoryMessage(int days) {
        LocalDate to = LocalDate.now(clock);
        LocalDate from = to.minusDays(days);
        // adminChatId로 사용자 UUID 조회 — 미설정이면 데이터 없음 메시지
        return userService.findUserIdByTelegramChatId(adminChatId())
                .map(userId -> {
                    List<PortfolioOrderResponse> list = portfolioService.getHistory(userId, from, to).stream()
                            .map(PortfolioOrderResponse::from).toList();
                    if (list.isEmpty()) return "최근 " + days + "일 거래 내역이 없습니다.";
                    StringBuilder sb = new StringBuilder("<b>최근 " + days + "일 거래 내역</b>\n");
                    list.forEach(h -> sb.append("%s %s %s %s %s @ %s%n".formatted(
                            h.tradeDate(), h.ticker(), h.direction(), h.orderType(),
                            Quantities.normalize(h.quantity()).toPlainString(), h.currency().format(h.price()))));
                    return sb.toString().trim();
                })
                .orElse(NOT_LINKED_MSG);
    }

    private int parseHistoryDays(String text) {
        String[] parts = text.split("\\s+");
        if (parts.length >= 2) {
            try { return Integer.parseInt(parts[1]); } catch (NumberFormatException _) {}
        }
        return 7;
    }

    // 명령을 허용하는 관리자 텔레그램 채팅 ID — 미설정이면 빈 문자열(어떤 chatId도 인가되지 않음)
    private String adminChatId() {
        return props.chatId() == null ? "" : props.chatId();
    }

    private boolean isUnauthorized(long chatId) {
        return !String.valueOf(chatId).equals(adminChatId());
    }
}
