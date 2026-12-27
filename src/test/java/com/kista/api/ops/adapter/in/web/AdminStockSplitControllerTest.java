package com.kista.api.ops.adapter.in.web;

import com.kista.api.app.RootSecurityPolicy;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.api.ops.application.service.AdminService;
import com.kista.api.ops.application.service.AdminStockSplitService;
import com.kista.api.ops.domain.model.SplitApplyRequest;
import com.kista.api.ops.domain.model.SplitLedgerValues;
import com.kista.api.ops.domain.model.StockSplitConfirmRequest;
import com.kista.api.ops.domain.model.StockSplitRegisterRequest;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import com.kista.tradingcore.trading.domain.model.SplitConversion;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import com.kista.tradingcore.trading.domain.model.StockSplitSummary;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.adminToken;
import static com.kista.shared.support.WebMvcTestSupport.userTokenWithRole;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminStockSplitController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminStockSplitControllerTest {

    private static final String BASE = "/api/admin/stock-splits";
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID SPLIT_ID = UUID.randomUUID();
    private static final LocalDate EX_DATE = LocalDate.of(2026, 11, 16);
    private static final SplitValues BEFORE = new SplitValues(new BigDecimal("117"), new BigDecimal("100.01"), new BigDecimal("110.00"));
    private static final SplitValues AFTER = new SplitValues(new BigDecimal("234"), new BigDecimal("50.01"), new BigDecimal("55.00"));
    private static final String REGISTER = """
            {"ticker":"TQQQ","exDate":"2026-11-16","fromQuantity":1,"toQuantity":2}""";
    private static final String CONFIRM = """
            {"exDate":"2026-11-16","fromQuantity":1,"toQuantity":1.0005}""";

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean AdminStockSplitService adminStockSplit;
    @MockitoBean AdminService adminUser;

    private final Strategy strategy = TradingFixtures.aStrategy().ticker(StrategyTicker.TQQQ).build();
    private final TradingAccount account = TradingAccount.from(TradingFixtures.anAccount().build());

    private static StockSplit split(SplitRatio ratio, StockSplitSource source) {
        return new StockSplit(SPLIT_ID, StrategyTicker.TQQQ, EX_DATE, ratio, source, null, StockSplitStatus.DETECTED);
    }

    private static StockSplitSummary summary() {
        return new StockSplitSummary(split(new SplitRatio(BigDecimal.ONE, BigDecimal.TWO), StockSplitSource.ADMIN), Instant.parse("2026-11-13T21:00:00Z"), 2, 0);
    }

    private SplitApplicationView pendingView() {
        SplitApplication application = new SplitApplication(UUID.randomUUID(), strategy.id(), SPLIT_ID, null, null, null, SplitApplicationStatus.PENDING, null, null, null, null);
        return new SplitApplicationView(summary().split(), application, strategy, account, BEFORE,
                new SplitConversion(AFTER.holdings(), AFTER.avgPrice(), AFTER.closingPrice(), new BigDecimal("0.5")),
                null, null, new BigDecimal("234"), null, "사유가 필요합니다.", List.of(LocalDate.of(2026, 11, 14)));
    }

    private SplitApplicationView appliedView() {
        SplitApplication application = new SplitApplication(UUID.randomUUID(), strategy.id(), SPLIT_ID, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("12.34"),
                SplitApplicationStatus.APPLIED, BEFORE, AFTER, ADMIN, Instant.parse("2026-11-16T13:30:00Z"));
        return new SplitApplicationView(summary().split(), application, strategy, account, BEFORE, null,
                new SplitConversion(AFTER.holdings(), AFTER.avgPrice(), AFTER.closingPrice(), BigDecimal.ZERO), AFTER, null, null, null, List.of());
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String body) throws Exception {
        if (body != null) request.contentType("application/json").content(body);
        return mockMvc.perform(request.with(csrf()).with(authentication(adminToken(ADMIN))));
    }

    private void givenOwner(String nickname) {
        when(adminUser.listAll()).thenReturn(List.of(new UserSummary(account.userId(), nickname, UserStatus.ACTIVE, UserRole.USER, Instant.EPOCH)));
    }

    private String applyBody(String replace, String with) {
        return """
                {"strategyId":"%s","expectedBefore":{"holdings":117,"avgPrice":100.01,"closingPrice":110.00},"expectedClosedTradeDates":["2026-11-14"],
                 "holdings":234,"avgPrice":50.01,"closingPrice":55.00,"cashInLieu":12.34,"reason":"확인함"}""".formatted(strategy.id()).replace(replace, with);
    }

    @Test
    void 목록은_비율과_발효_시각과_반영_수를_준다() throws Exception {
        when(adminStockSplit.list()).thenReturn(List.of(summary(), new StockSplitSummary(split(null, StockSplitSource.PRICE_CHECK), null, 0, 0)));

        call(get(BASE), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(SPLIT_ID.toString()))
                .andExpect(jsonPath("$.items[0].ticker").value("TQQQ"))
                .andExpect(jsonPath("$.items[0].exDate").value("2026-11-16"))
                .andExpect(jsonPath("$.items[0].fromQuantity").value(1))
                .andExpect(jsonPath("$.items[0].toQuantity").value(2))
                .andExpect(jsonPath("$.items[0].source").value("ADMIN"))
                .andExpect(jsonPath("$.items[0].status").value("DETECTED"))
                .andExpect(jsonPath("$.items[0].effectiveAt").value("2026-11-13T21:00:00Z"))
                .andExpect(jsonPath("$.items[0].pendingCount").value(2))
                .andExpect(jsonPath("$.items[0].appliedCount").value(0))
                .andExpect(jsonPath("$.items[1].fromQuantity").value((Object) null))
                .andExpect(jsonPath("$.items[1].toQuantity").value((Object) null))
                .andExpect(jsonPath("$.items[1].effectiveAt").value((Object) null));
    }

    @Test
    void 등록은_201과_Location을_준다() throws Exception {
        when(adminStockSplit.register(ADMIN, new StockSplitRegisterRequest(StrategyTicker.TQQQ, EX_DATE, BigDecimal.ONE, BigDecimal.TWO))).thenReturn(summary());

        call(post(BASE), REGISTER).andExpect(status().isCreated())
                .andExpect(header().string("Location", BASE + "/" + SPLIT_ID))
                .andExpect(jsonPath("$.id").value(SPLIT_ID.toString()));
    }

    @Test
    void 확정은_소수_넷째_자리_비율을_받는다() throws Exception {
        when(adminStockSplit.confirm(ADMIN, SPLIT_ID, new StockSplitConfirmRequest(EX_DATE, BigDecimal.ONE, new BigDecimal("1.0005")))).thenReturn(summary());

        call(patch(BASE + "/{id}", SPLIT_ID), CONFIRM).andExpect(status().isOk()).andExpect(jsonPath("$.pendingCount").value(2));
    }

    @Test
    void 해제는_본문_없이_받는다() throws Exception {
        when(adminStockSplit.dismiss(ADMIN, SPLIT_ID)).thenReturn(summary());

        call(patch(BASE + "/{id}/dismiss", SPLIT_ID), null).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(SPLIT_ID.toString()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"fromQuantity\":1 | \"fromQuantity\":0 | fromQuantity | 이전 수량은 0보다 커야 합니다.",
            "\"toQuantity\":2 | \"toQuantity\":-2 | toQuantity | 이후 수량은 0보다 커야 합니다.",
            "\"toQuantity\":2 | \"toQuantity\":2.00005 | toQuantity | 이후 수량은 정수 8자리, 소수 4자리 이내여야 합니다.",
            "\"toQuantity\":2 | \"toQuantity\":123456789 | toQuantity | 이후 수량은 정수 8자리, 소수 4자리 이내여야 합니다.",
            "\"2026-11-16\" | null | exDate | 분할일은 필수입니다.",
            "\"TQQQ\" | null | ticker | 종목은 필수입니다."
    })
    void 잘못된_등록은_필드_문장과_함께_400이다(String from, String to, String field, String message) throws Exception {
        call(post(BASE), REGISTER.replace(from, to)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value(message));
        verifyNoInteractions(adminStockSplit);
    }

    @Test
    void 확정도_분할일과_비율을_검사한다() throws Exception {
        call(patch(BASE + "/{id}", SPLIT_ID), "{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.length()").value(3));
        verifyNoInteractions(adminStockSplit);
    }

    @Test
    void 모르는_종목은_400이다() throws Exception {
        call(post(BASE), REGISTER.replace("TQQQ", "NOPE")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("요청 형식이 올바르지 않습니다."));
    }

    @Test
    void 반영_상태는_소유자를_한_번만_조회해_붙인다() throws Exception {
        givenOwner("홍길동");
        when(adminStockSplit.applications(SPLIT_ID)).thenReturn(List.of(pendingView(), appliedView()));

        call(get(BASE + "/{id}/applications", SPLIT_ID), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].strategyId").value(strategy.id().toString()))
                .andExpect(jsonPath("$.items[0].accountId").value(account.id().toString()))
                .andExpect(jsonPath("$.items[0].accountNickname").value(account.nickname()))
                .andExpect(jsonPath("$.items[0].ownerNickname").value("홍길동"))
                .andExpect(jsonPath("$.items[0].broker").value(account.broker().name()))
                .andExpect(jsonPath("$.items[0].strategyType").value(strategy.type().name()))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].before.holdings").value(117))
                .andExpect(jsonPath("$.items[0].computed.holdings").value(234))
                .andExpect(jsonPath("$.items[0].computed.avgPrice").value(50.01))
                .andExpect(jsonPath("$.items[0].computed.fraction").value(0.5))
                .andExpect(jsonPath("$.items[0].applied").value((Object) null))
                .andExpect(jsonPath("$.items[0].brokerQuantity").value(234))
                .andExpect(jsonPath("$.items[0].reasonRequiredMessage").value("사유가 필요합니다."))
                .andExpect(jsonPath("$.items[0].closedTradeDates[0]").value("2026-11-14"))
                .andExpect(jsonPath("$.items[1].status").value("APPLIED"));
        verify(adminUser, times(1)).listAll();
    }

    @Test
    void 반영_응답은_계산값과_증권사_수량을_비우고_반영한_값을_준다() throws Exception {
        when(adminStockSplit.apply(eq(ADMIN), eq(SPLIT_ID), any())).thenReturn(appliedView());

        call(post(BASE + "/{id}/applications", SPLIT_ID), applyBody("", "")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.ownerNickname").value((Object) null))
                .andExpect(jsonPath("$.computed").value((Object) null))
                .andExpect(jsonPath("$.brokerQuantity").value((Object) null))
                .andExpect(jsonPath("$.before.holdings").value(117))
                .andExpect(jsonPath("$.applied.holdings").value(234))
                .andExpect(jsonPath("$.applied.closingPrice").value(55.00))
                .andExpect(jsonPath("$.closedTradeDates").isEmpty())
                .andExpect(jsonPath("$.closedTradeDates").isArray())
                .andExpect(jsonPath("$.cashInLieu").value(12.34))
                .andExpect(jsonPath("$.appliedAt").value("2026-11-16T13:30:00Z"));
        verify(adminStockSplit).apply(ADMIN, SPLIT_ID, new SplitApplyRequest(strategy.id(),
                new SplitLedgerValues(new BigDecimal("117"), new BigDecimal("100.01"), new BigDecimal("110.00")), List.of(LocalDate.of(2026, 11, 14)),
                new BigDecimal("234"), new BigDecimal("50.01"), new BigDecimal("55.00"), new BigDecimal("12.34"), "확인함"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"expectedClosedTradeDates\":[\"2026-11-14\"], |  '' | expectedClosedTradeDates | 리포트 없이 닫을 거래일 목록은 필수입니다. 없으면 빈 목록이어야 합니다.",
            "[\"2026-11-14\"] | [null] | expectedClosedTradeDates[0] | 거래일은 비울 수 없습니다.",
            "\"holdings\":117, | '' | expectedBefore.holdings | 보유 수량은 필수입니다.",
            "\"holdings\":234 | \"holdings\":-1 | holdings | 보유 수량은 0 이상이어야 합니다.",
            "\"avgPrice\":50.01 | \"avgPrice\":0 | avgPrice | 평단은 0보다 커야 합니다.",
            "\"closingPrice\":55.00 | \"closingPrice\":12345678901 | closingPrice | 종가는 정수 10자리, 소수 2자리 이내여야 합니다.",
            "\"cashInLieu\":12.34 | \"cashInLieu\":-0.01 | cashInLieu | 끝수 대금은 0보다 커야 합니다."
    })
    void 잘못된_반영은_필드_문장과_함께_400이다(String from, String to, String field, String message) throws Exception {
        call(post(BASE + "/{id}/applications", SPLIT_ID), applyBody(from, to)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value(message));
        verifyNoInteractions(adminStockSplit);
    }

    // NUL은 jsonb에 저장할 수 없다
    @Test
    void 사유는_500자까지_받고_NUL_문자는_거절한다() throws Exception {
        when(adminStockSplit.apply(any(), any(), any())).thenReturn(appliedView());
        String url = BASE + "/{id}/applications";
        call(post(url, SPLIT_ID), applyBody("확인함", "가".repeat(499) + "\\n")).andExpect(status().isOk());

        call(post(url, SPLIT_ID), applyBody("확인함", "가".repeat(501))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("reason"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("사유는 500자 이내여야 합니다."));
        call(post(url, SPLIT_ID), applyBody("확인함", "확인\\u0000함")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("reason"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("사유에 사용할 수 없는 문자가 있습니다."));
        verify(adminStockSplit, times(1)).apply(any(), any(), any());
    }

    @Test
    void 화면이_본_값이_통째로_없으면_400이다() throws Exception {
        call(post(BASE + "/{id}/applications", SPLIT_ID), "{\"strategyId\":\"" + strategy.id() + "\",\"holdings\":1,\"expectedClosedTradeDates\":[]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("expectedBefore"));
    }

    @Test
    void 이미_반영한_전략은_이유를_담은_400이다() throws Exception {
        when(adminStockSplit.apply(any(), any(), any())).thenThrow(new IllegalStateException("이미 반영한 전략입니다."));

        call(post(BASE + "/{id}/applications", SPLIT_ID), applyBody("", "")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("이미 반영한 전략입니다."));
    }

    @Test
    void 없는_분할은_404다() throws Exception {
        when(adminStockSplit.applications(SPLIT_ID)).thenThrow(new NoSuchElementException("주식분할을 찾을 수 없습니다."));

        call(get(BASE + "/{id}/applications", SPLIT_ID), null).andExpect(status().isNotFound());
    }

    @Test
    void 끝수_대금은_금액을_넘긴다() throws Exception {
        when(adminStockSplit.recordCashInLieu(ADMIN, SPLIT_ID, strategy.id(), new BigDecimal("12.34"))).thenReturn(appliedView());

        call(patch(BASE + "/{id}/applications/{strategyId}/cash-in-lieu", SPLIT_ID, strategy.id()), "{\"amount\":12.34}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.cashInLieu").value(12.34));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"amount\":-1}", "{\"amount\":0}", "{\"amount\":0.001}"})
    void 잘못된_끝수_대금은_400이다(String body) throws Exception {
        call(patch(BASE + "/{id}/applications/{strategyId}/cash-in-lieu", SPLIT_ID, strategy.id()), body).andExpect(status().isBadRequest());
        verifyNoInteractions(adminStockSplit);
    }

    @Test
    void 관리자가_아니면_403이다() throws Exception {
        for (MockHttpServletRequestBuilder request : List.of(get(BASE), post(BASE), patch(BASE + "/{id}", SPLIT_ID), patch(BASE + "/{id}/dismiss", SPLIT_ID),
                get(BASE + "/{id}/applications", SPLIT_ID), post(BASE + "/{id}/applications", SPLIT_ID),
                patch(BASE + "/{id}/applications/{strategyId}/cash-in-lieu", SPLIT_ID, strategy.id()))) {
            mockMvc.perform(request.with(csrf()).with(authentication(userTokenWithRole(UUID.randomUUID())))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(adminStockSplit);
    }
}
