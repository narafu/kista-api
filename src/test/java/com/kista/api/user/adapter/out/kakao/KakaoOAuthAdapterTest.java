package com.kista.api.user.adapter.out.kakao;

import com.kista.api.user.application.port.output.KakaoOAuthPort.KakaoUserInfo;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

class KakaoOAuthAdapterTest {

    @Test
    void 인가_코드로_토큰을_교환하고_사용자_정보를_조회한다() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        KakaoProperties properties = new KakaoProperties("test-client-id", "test-secret");
        KakaoOAuthAdapter adapter = new KakaoOAuthAdapter(builder.build(), properties);

        // 토큰 교환 요청 — grant_type/client_id/redirect_uri/code/client_secret 폼 파라미터 검증
        server.expect(requestTo("https://kauth.kakao.com/oauth/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", "application/x-www-form-urlencoded"))
                .andExpect(request -> {
                    String body = ((MockClientHttpRequest) request).getBodyAsString();
                    assertThat(body).contains("grant_type=authorization_code");
                    assertThat(body).contains("client_id=test-client-id");
                    assertThat(body).contains("code=auth-code");
                    assertThat(body).contains("redirect_uri=http%3A%2F%2Flocalhost%3A3000%2Fcallback");
                    assertThat(body).contains("client_secret=test-secret");
                })
                .andRespond(withSuccess("""
                        {
                          "access_token": "kakao-access-token",
                          "token_type": "bearer",
                          "refresh_token": "kakao-refresh-token",
                          "expires_in": 21599,
                          "scope": "account_email profile_nickname",
                          "refresh_token_expires_in": 5184000
                        }
                        """, MediaType.APPLICATION_JSON));

        // 사용자 정보 조회 요청 — Bearer 토큰 헤더 검증 + properties.nickname 파싱 확인
        // MockRestServiceServer는 실제 요청 발생 이후 expectation 추가를 허용하지 않으므로 미리 등록
        server.expect(requestTo("https://kapi.kakao.com/v2/user/me"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer kakao-access-token"))
                .andRespond(withSuccess("""
                        {
                          "id": 123456789,
                          "connected_at": "2024-01-01T00:00:00Z",
                          "properties": {
                            "nickname": "테스트유저"
                          },
                          "kakao_account": {
                            "profile": {
                              "nickname": "테스트유저"
                            }
                          }
                        }
                        """, MediaType.APPLICATION_JSON));

        String accessToken = adapter.exchangeCodeForToken("auth-code", "http://localhost:3000/callback");

        assertThat(accessToken).isEqualTo("kakao-access-token");

        KakaoUserInfo userInfo = adapter.getUserInfo(accessToken);

        assertThat(userInfo.kakaoId()).isEqualTo("123456789");
        assertThat(userInfo.nickname()).isEqualTo("테스트유저");
        server.verify();
    }

    // 만료·재사용·위조 인가 코드 — 클라이언트 입력 오류라 400(IAE)이고 서버 오류로 보고하지 않는다
    @Test
    void 토큰_교환_시_카카오가_invalid_grant를_응답하면_입력_오류로_바꾼다() {
        assertThatThrownBy(() -> exchangeWith(withBadRequest().body("""
                {"error":"invalid_grant","error_description":"authorization code not found","error_code":"KOE320"}
                """))).isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("KOE320");
    }

    // redirect_uri 불일치도 invalid_grant로 오지만 우리 쪽 설정 문제다 — 입력 오류로 묻히면 로그인 전체가 막혀도 보고되지 않는다
    @Test
    void 토큰_교환_시_redirect_uri_불일치는_HttpClientErrorException이_전파된다() {
        assertThatThrownBy(() -> exchangeWith(withBadRequest().body("""
                {"error":"invalid_grant","error_description":"Redirect URI mismatch.","error_code":"KOE303"}
                """))).isInstanceOf(HttpClientErrorException.class);
    }

    // 앱 키 설정 오류 등은 우리 쪽 문제 — 500과 오류 보고로 드러나야 한다
    @Test
    void 토큰_교환_시_그_밖의_4xx는_HttpClientErrorException이_전파된다() {
        assertThatThrownBy(() -> exchangeWith(withUnauthorizedRequest().body("""
                {"error":"invalid_client","error_code":"KOE010"}
                """))).isInstanceOf(HttpClientErrorException.class);
    }

    @Test
    void 인가_코드가_없으면_카카오를_부르지_않고_입력_오류로_거절한다() {
        KakaoOAuthAdapter adapter = new KakaoOAuthAdapter(RestClient.create("http://unused.invalid"), new KakaoProperties("id", "secret"));

        assertThatThrownBy(() -> adapter.exchangeCodeForToken(null, "http://localhost:3000/callback"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // id 없는 응답을 받아들이면 서로 다른 사람이 kakaoId "null" 한 계정을 함께 쓰게 된다
    @Test
    void 사용자_정보에_id가_없으면_거절한다() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer.bindTo(builder).build().expect(requestTo("https://kapi.kakao.com/v2/user/me"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        KakaoOAuthAdapter adapter = new KakaoOAuthAdapter(builder.build(), new KakaoProperties("id", "secret"));

        assertThatThrownBy(() -> adapter.getUserInfo("token")).isInstanceOf(IllegalStateException.class);
    }

    private static String exchangeWith(ResponseCreator response) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer.bindTo(builder).build().expect(requestTo("https://kauth.kakao.com/oauth/token")).andRespond(response);
        return new KakaoOAuthAdapter(builder.build(), new KakaoProperties("id", "secret"))
                .exchangeCodeForToken("code", "http://localhost:3000/callback");
    }

    @Test
    void 사용자_정보_조회_시_카카오가_5xx를_응답하면_HttpServerErrorException이_전파된다() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        KakaoProperties properties = new KakaoProperties("test-client-id", "test-secret");
        KakaoOAuthAdapter adapter = new KakaoOAuthAdapter(builder.build(), properties);

        server.expect(requestTo("https://kapi.kakao.com/v2/user/me"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());

        assertThatThrownBy(() -> adapter.getUserInfo("kakao-access-token"))
                .isInstanceOf(HttpServerErrorException.class);
        server.verify();
    }
}
