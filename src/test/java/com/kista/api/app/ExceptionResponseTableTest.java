package com.kista.api.app;

import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.MonthlyClosing;
import com.kista.api.finance.domain.model.RestoreBlockedException;
import com.kista.api.market.domain.model.CandleUnavailableException;
import com.kista.api.ops.adapter.in.web.dto.SettingsRejectedException;
import com.kista.api.user.domain.auth.InvalidRefreshTokenException;
import com.kista.api.user.domain.model.ConsentVersionChangedException;
import com.kista.api.user.domain.model.SignupIncompleteException;
import com.kista.api.user.domain.model.SignupNotCancellableException;
import com.kista.api.user.domain.model.User;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import com.kista.shared.platform.web.ProblemDetailMappingContributor;
import com.kista.shared.platform.web.ProblemDetailMappings;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.broker.domain.model.BrokerApiException;
import com.kista.tradingcore.broker.domain.model.BrokerCallFailedException;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.BrokerPermissionDeniedException;
import com.kista.tradingcore.broker.domain.model.BrokerRateLimitException;
import com.kista.tradingcore.matching.domain.strategy.PrivacyValuationException;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeConflictException;
import com.kista.tradingcore.trading.domain.model.DuplicateStrategyTickerException;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.OrderCancelException;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import com.kista.tradingcore.trading.domain.model.StrategyStatusConflictException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// root·trading-core 예외→HTTP 응답 표(한 애플리케이션) — 컨트롤러가 던진 예외가 MVC 예외 해석을 거쳐 어떤 status·title·code·detail이 되고
// 오류 보고(AppErrorRaisedEvent)가 나가는지 고정한다. 처리기 클래스를 참조하지 않아 처리기 구조를 바꿔도 같은 표로 검증한다
@WebMvcTest(controllers = ExceptionResponseTableTest.ThrowingController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import({ExceptionResponseTableTest.ThrowingController.class, ApiExceptionReporter.class})
@RecordApplicationEvents
@Execution(ExecutionMode.SAME_THREAD)
class ExceptionResponseTableTest {

    private static final String INTERNAL_ERROR_DETAIL = "예기치 않은 오류가 발생했습니다.";
    private static final Instant RETRY_AFTER = Instant.parse("2026-11-14T00:00:00Z"); // 쿨다운 재신청 가능 시각

    // 예외 1종의 기대 응답 — code·detail null이면 응답에 키 없음(빈 detail도 직렬화에서 빠진다) / reported는 오류 보고 이벤트 발행 여부
    record Row(String name, Supplier<Exception> exception, int status, String title, String code, String detail, boolean reported) {
        @Override
        public String toString() { return name; }
    }

    static final List<Row> ROWS = List.of(
            new Row("InvalidRefreshToken", () -> new InvalidRefreshTokenException("토큰이 만료되었습니다."), 401, "Unauthorized", null, "토큰이 만료되었습니다.", false),
            new Row("CandleUnavailable", () -> new CandleUnavailableException("캔들을 불러오지 못했습니다."), 503, "Broker API Error", "BROKER_UNAVAILABLE",
                    "캔들을 불러오지 못했습니다.", false),
            // 증권사 자격증명·한도
            new Row("BrokerPermissionDenied", BrokerPermissionDeniedException::new, 422, "Broker Permission Denied", "BROKER_PERMISSION_DENIED", new BrokerPermissionDeniedException().getMessage(), false),
            new Row("BrokerCredential", BrokerCredentialException::new, 422, "Invalid Broker Credentials", "BROKER_CREDENTIAL_INVALID", new BrokerCredentialException().getMessage(), false),
            new Row("BrokerRateLimit", BrokerRateLimitException::new, 429, "Broker Rate Limit", "BROKER_RATE_LIMITED", new BrokerRateLimitException().getMessage(), false),
            // 증권사 API 실패 — 벤더 표기 title, 고정 문구, 오류 보고
            new Row("BrokerApi", () -> new StubBrokerApiException("Toss", "원본 응답 바디"), 503, "Toss API Error", "BROKER_UNAVAILABLE",
                    "증권사 API 조회에 실패했습니다. 잠시 후 다시 시도해주세요.", true),
            // 증권사·시세 호출의 예상 밖 실패 — 502는 kista-ui 재시작 안내와 상태 코드가 겹쳐 code가 반드시 실린다
            new Row("BrokerCallFailed", () -> new BrokerCallFailedException(new IllegalStateException("종가 없음")), 502, "Bad Gateway", "BROKER_CALL_FAILED",
                    "증권사 API 조회에 실패했습니다. 잠시 후 다시 시도할 수 있습니다.", false),
            // 매매·전략 409
            new Row("StrategyStatusConflict", () -> new StrategyStatusConflictException("이미 일시중지된 전략입니다."), 409, "Conflict", null, "이미 일시중지된 전략입니다.", false),
            // 메시지의 orderId는 응답에 싣지 않는다
            new Row("OrderStateConflict", () -> new OrderStateConflictException("주문이 삭제됨: orderId=abc"), 409, "Conflict", null,
                    "주문 상태가 그사이 바뀌었습니다. 새로고침한 뒤 다시 시도하시기 바랍니다.", false),
            new Row("PrivacyValuation", () -> new PrivacyValuationException("PRIVACY 배수 산출 불가 — FIDA 자산이 0 이하입니다."), 422, "Unprocessable Content", null,
                    "PRIVACY 배수 산출 불가 — FIDA 자산이 0 이하입니다.", false),
            new Row("OrderCancel", () -> new OrderCancelException("취소 가능한 상태가 아닙니다."), 409, "Conflict", "ORDER_NOT_CANCELLABLE", "취소 가능한 상태가 아닙니다.", false),
            new Row("PrivacyTradeConflict", () -> new PrivacyTradeConflictException("이미 있습니다."), 409, "Conflict", null, "이미 있습니다.", false),
            new Row("DuplicateStrategyTicker", DuplicateStrategyTickerException::new, 409, "Conflict", null, new DuplicateStrategyTickerException().getMessage(), false),
            new Row("DuplicateAccount", () -> new Account.DuplicateAccountException("12345678"), 409, "Conflict", "DUPLICATE_ACCOUNT",
                    new Account.DuplicateAccountException("12345678").getMessage(), false),
            // 사용자·가계부 409
            new Row("UserAlreadyActive", User.AlreadyActiveException::new, 409, "Conflict", null, new User.AlreadyActiveException().getMessage(), false),
            new Row("SignupIncomplete", SignupIncompleteException::new, 409, "Conflict", "SIGNUP_INCOMPLETE", new SignupIncompleteException().getMessage(), false),
            new Row("SignupNotCancellable", SignupNotCancellableException::new, 409, "Conflict", "SIGNUP_NOT_CANCELLABLE", new SignupNotCancellableException().getMessage(), false),
            new Row("ConsentVersionChanged", () -> new ConsentVersionChangedException("v2"), 409, "Conflict", "CONSENT_VERSION_CHANGED",
                    new ConsentVersionChangedException("v2").getMessage(), false), // currentVersion은 ConsentControllerTest
            new Row("BudgetOverlappingPeriod", () -> new FinanceBudget.OverlappingPeriodException("기간이 겹칩니다."), 409, "Conflict", null, "기간이 겹칩니다.", false),
            new Row("DuplicateAccountNo", () -> new FinanceAccount.DuplicateAccountNoException(), 409, "Conflict", null,
                    new FinanceAccount.DuplicateAccountNoException().getMessage(), false),
            new Row("LinkedAssetSnapshots", FinanceAccount.LinkedAssetSnapshotsException::new, 409, "Conflict", null,
                    new FinanceAccount.LinkedAssetSnapshotsException().getMessage(), false),
            new Row("DuplicateCategoryName", () -> new FinanceCategory.DuplicateNameException("식비"), 409, "Conflict", null,
                    new FinanceCategory.DuplicateNameException("식비").getMessage(), false),
            new Row("CategorySubtreeConflict", () -> new FinanceCategory.SubtreeConflictException("다른 장부의 하위 카테고리가 있어 삭제할 수 없습니다: 외식"), 409, "Conflict", null,
                    "다른 장부의 하위 카테고리가 있어 삭제할 수 없습니다: 외식", false),
            new Row("InvalidInvitationState", () -> new FinanceGroupInvitation.InvalidInvitationStateException("만료된 초대입니다."), 409, "Conflict", null,
                    "만료된 초대입니다.", false),
            new Row("MembershipConflict", () -> new FinanceGroup.MembershipConflictException("이미 소속입니다."), 409, "Conflict", null, "이미 소속입니다.", false),
            new Row("MonthClosed", () -> new MonthlyClosing.MonthClosedException("2026-10"), 409, "Conflict", "MONTH_CLOSED",
                    new MonthlyClosing.MonthClosedException("2026-10").getMessage(), false),
            new Row("RestoreBlocked", () -> new RestoreBlockedException("연결된 계좌가 삭제되어 복구할 수 없습니다."), 409, "Conflict", "RESTORE_BLOCKED",
                    "연결된 계좌가 삭제되어 복구할 수 없습니다.", false),
            // 범용 JDK 예외(GENERIC)
            new Row("Security", () -> new SecurityException("본인 자료가 아닙니다."), 403, "Access Denied", "ACCESS_DENIED", "본인 자료가 아닙니다.", false),
            new Row("IllegalState", () -> new IllegalStateException("상태가 맞지 않습니다."), 400, "Invalid State", null, "상태가 맞지 않습니다.", false),
            new Row("IllegalArgument", () -> new IllegalArgumentException("값이 틀렸습니다."), 400, "Invalid Request", null, "값이 틀렸습니다.", false),
            // 필드 귀속 IAE 하위 예외 — detail은 요약 문장, 필드 문장은 fieldErrors(아래 field_rejection_… 테스트)
            new Row("FieldRejected", () -> new FieldRejectedException("ticker", "값이 틀렸습니다."), 400, "Invalid Request", null, "입력값을 확인해 주세요.", false),
            new Row("SettingsRejected", () -> new SettingsRejectedException(List.of(new ProblemDetailMappings.FieldRejection("brokers[TOSS]", "증권사 설정은 필수입니다."))),
                    400, "Validation Failed", null, "입력값을 확인해 주세요.", false),
            new Row("NoSuchElement", () -> new NoSuchElementException("id=abc"), 404, "Resource Not Found", null, "요청한 정보를 찾을 수 없습니다.", false),
            new Row("DateTimeParse", () -> {
                try { LocalDate.parse("2026-13-01"); return null; } catch (Exception e) { return e; }
            }, 400, "Invalid Date Format", null, "날짜 형식이 올바르지 않습니다.", false),
            // 미매핑 — 500 + 보고, 클라이언트 이탈 — 503 빈 detail + 미보고
            new Row("Unmapped", () -> new RuntimeException("boom"), 500, "Internal Server Error", null, INTERNAL_ERROR_DETAIL, true),
            new Row("ClientDisconnect", () -> new RuntimeException(new IOException("Broken pipe")), 503, "Client Disconnected", null, null, false)
    );

    @Autowired List<ProblemDetailMappingContributor> contributors; // 모듈 매핑 기여 빈 전부 — 슬라이스가 WebMvcConfigurer로 올린다

    @Autowired MockMvc mockMvc;
    @Autowired ApplicationEvents events;

    static List<Row> rows() { return ROWS; }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void thrown_exception_maps_to_table_row(Row row) throws Exception {
        ResultActions result = mockMvc.perform(get("/test/throw/{index}", ROWS.indexOf(row)));

        expectProblem(result, row.status(), row.title(), row.code(), row.detail());
        assertThat(events.stream(AppErrorRaisedEvent.class).count()).isEqualTo(row.reported() ? 1 : 0);
    }

    // 표 밖에서 따로 검증하는 매핑 — 쿨다운(429 + 헤더), 프레임워크 요청 오류(framework_request_errors_map_without_report)
    private static final Set<Class<? extends Exception>> COVERED_OUTSIDE_ROWS = Set.of(
            User.CooldownException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class,
            NoResourceFoundException.class,
            HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class,
            HttpMediaTypeNotAcceptableException.class);

    // 매핑을 새로 기여하고 표에 행을 안 넣으면 여기서 깨진다 — 슬라이스 테스트가 아니라 이 표가 4xx 매핑을 잡는다
    @Test
    void every_mapped_exception_has_a_row() {
        Set<Class<? extends Exception>> mapped = new HashSet<>(ProblemDetailMappings.GENERIC.keySet());
        contributors.forEach(contributor -> {
            mapped.addAll(contributor.mappings().keySet());
            mapped.addAll(contributor.responders().keySet());
        });
        // 운영과 같은 상위 클래스 탐색으로 행마다 실제로 걸리는 매핑을 모은다 — 하위 예외 행이 상위 매핑을 덮은 것으로 치지 않는다
        Map<Class<? extends Exception>, Class<?>> self = new HashMap<>();
        mapped.forEach(type -> self.put(type, type));
        Set<Class<?>> covered = new HashSet<>();
        ROWS.forEach(row -> covered.add(ProblemDetailMappings.resolve(row.exception().get(), self)));

        List<String> missing = mapped.stream()
                .filter(type -> !COVERED_OUTSIDE_ROWS.contains(type))
                .filter(type -> !covered.contains(type))
                .map(Class::getName)
                .sorted()
                .toList();
        assertThat(missing).as("표에 행이 없는 매핑 예외").isEmpty();
    }

    @Test
    void cooldown_maps_to_429_with_retry_after_header_and_property() throws Exception {
        ResultActions result = mockMvc.perform(get("/test/cooldown"));

        expectProblem(result, 429, "Cooldown Active", "COOLDOWN_ACTIVE", new User.CooldownException(RETRY_AFTER).getMessage());
        result.andExpect(header().string(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER.getEpochSecond())))
                .andExpect(jsonPath("$.retryAfter").value(RETRY_AFTER.toString()));
        assertThat(events.stream(AppErrorRaisedEvent.class).count()).isZero();
    }

    // 필드 1개 — detail은 요약 문장, 필드 문장은 fieldErrors에만(토스트와 필드에 같은 문장이 두 번 나오지 않게)
    @Test
    void validation_failure_with_one_field_puts_sentence_only_in_field_errors() throws Exception {
        ResultActions result = mockMvc.perform(post("/test/validate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\",\"items\":[{\"price\":\"1\"}]}"));

        expectProblem(result, 400, "Validation Failed", null, "입력값을 확인해 주세요.");
        result.andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("name"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("이름은 필수입니다."));
        assertThat(events.stream(AppErrorRaisedEvent.class).count()).isZero();
    }

    // 여러 필드 — 중첩 경로는 Spring 표기(items[0].price) 그대로
    @Test
    void validation_failure_with_many_fields_lists_each_with_spring_path() throws Exception {
        ResultActions result = mockMvc.perform(post("/test/validate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\",\"items\":[{\"price\":\"\"}]}"));

        expectProblem(result, 400, "Validation Failed", null, "입력값을 확인해 주세요.");
        result.andExpect(jsonPath("$.fieldErrors.length()").value(2))
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'name')].detail").value("이름은 필수입니다."))
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'items[0].price')].detail").value("가격은 필수입니다."));
    }

    // 필드를 지목한 도메인 거절도 같은 모양 — 필드 없는 IAE(IllegalArgument 행)는 detail 원문 그대로
    @Test
    void field_rejection_puts_sentence_only_in_field_errors() throws Exception {
        Row row = ROWS.stream().filter(r -> r.name().equals("FieldRejected")).findFirst().orElseThrow();

        mockMvc.perform(get("/test/throw/{index}", ROWS.indexOf(row)))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("ticker"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("값이 틀렸습니다."));
    }

    @Test
    void framework_request_errors_map_without_report() throws Exception {
        // 바디 파싱 실패 / 필수 파라미터 누락 / 타입 불일치 / 없는 경로 / 미지원 메서드 / 미지원 본문·응답 형식
        expectProblem(mockMvc.perform(post("/test/validate").contentType(MediaType.APPLICATION_JSON).content("{")),
                400, "Malformed Request", null, "요청 형식이 올바르지 않습니다.");
        expectProblem(mockMvc.perform(get("/test/param")), 400, "Bad Request", null, "필수 요청 값이 누락되었습니다.");
        expectProblem(mockMvc.perform(get("/test/param").param("n", "abc")), 400, "Bad Request", null, "요청 값의 형식이 올바르지 않습니다.");
        expectProblem(mockMvc.perform(get("/no-such-path")), 404, "Not Found", null, "요청한 경로를 찾을 수 없습니다.");
        expectProblem(mockMvc.perform(post("/test/param")), 405, "Method Not Allowed", null, "지원하지 않는 요청 방식입니다.");
        expectProblem(mockMvc.perform(post("/test/validate").contentType(MediaType.TEXT_PLAIN).content("x")),
                415, "Unsupported Media Type", null, "지원하지 않는 요청 본문 형식입니다.");
        expectProblem(mockMvc.perform(get("/test/param").param("n", "1").accept(MediaType.IMAGE_PNG)),
                406, "Not Acceptable", null, "지원하지 않는 응답 형식입니다.");
        assertThat(events.stream(AppErrorRaisedEvent.class).count()).isZero();
    }

    private static void expectProblem(ResultActions result, int status, String title, String code, String detail) throws Exception {
        result.andExpect(status().is(status))
                .andExpect(jsonPath("$.title").value(title))
                .andExpect(detail == null ? jsonPath("$.detail").doesNotExist() : jsonPath("$.detail").value(detail))
                .andExpect(code == null ? jsonPath("$.code").doesNotExist() : jsonPath("$.code").value(code));
    }

    // broker 밖 테스트용 벤더 중립 BrokerApiException — api 테스트는 tradingcore.support를 쓰지 못해(RootPackageBoundaryTest) 자체 최소 서브클래스를 둔다
    private static class StubBrokerApiException extends BrokerApiException {
        StubBrokerApiException(String vendorLabel, String message) {
            super(vendorLabel, message, null);
        }
    }

    // 표의 예외를 그대로 던지는 테스트 전용 컨트롤러(테스트 클래스 중첩이라 스캔 대상이 아니다 — @Import로만 올린다)
    @RestController
    static class ThrowingController {

        record Body(@NotBlank(message = "이름은 필수입니다.") String name, @NotEmpty(message = "항목을 하나 이상 입력해야 합니다.") List<@Valid Item> items) {}

        record Item(@NotBlank(message = "가격은 필수입니다.") String price) {}

        @GetMapping("/test/throw/{index}")
        void throwRow(@PathVariable int index) throws Exception {
            throw ROWS.get(index).exception().get();
        }

        @GetMapping("/test/cooldown")
        void cooldown() {
            throw new User.CooldownException(RETRY_AFTER);
        }

        @PostMapping("/test/validate")
        void validate(@Valid @RequestBody Body body) {}

        @GetMapping("/test/param")
        int param(@RequestParam int n) { return n; }
    }
}
