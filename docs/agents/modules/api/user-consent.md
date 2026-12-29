## com.kista.api.user — 약관 동의

- 시행 목록은 `application.yml` `terms.versions`(`TermsProperties`)다. 비었거나 시행 전이면 기능이 꺼지고 동의 기록도 읽지 않는다. 시행한 버전은 지우지 않는다(기한 계산에 쓴다). 켜는 순서는 api(꺼짐) → 본문이 든 kista-ui → 버전을 넣은 api다.
- 동의 여부는 `UserStatus`와 다른 축이다. 시행 중 신규는 `users.signup_pending_at`을 채워 저장하고 `NewUserRegisteredEvent`를 내지 않는다. `ConsentService.agree`가 그때의 승인 설정으로 상태를 정하고 이벤트를 한 번 낸다. null이면 기존 회원이다.
- `signup_pending_at`은 `updatable = false`다. `save()`로 바뀌지 않고 `UserPort.completeSignup`만 비운다.
- 기존 회원 기한은 마지막으로 동의한 버전의 다음 버전 시행 시각 + `grace-period`다. 만 14세 확인은 한 번만 받는다.
- 동의·가입 취소·정리는 `UserPort.lock`으로 사용자 행을 잠근 뒤 상태를 읽는다. `UserPort.lock` 앞에서 `User`를 읽으면 영속성 컨텍스트의 옛 값이 남는다.
- 가입 취소와 하루 뒤 정리(`SignupCleanupScheduler`)는 `SignupCanceller` 하나를 쓴다. 회원이 된 적이 없어 하드 삭제하고 `UserDeletedEvent`를 내지 않는다. 증권 계좌·가계부·동의 기록이 있으면 지우지 않는다. 관리자 seed는 자동 정리에서 뺀다.
- 동의 전 신규는 관리자 목록·상태별 집계·일괄 승인에서 빠지고, 승인·반려하면 409 `SIGNUP_INCOMPLETE`다.
- `user_consents`는 버전·항목·시각만 담는다(IP·User-Agent 없음). 탈퇴 30일 정리 때 함께 지운다.
- 급히 끄기: 버전을 빼고 배포한 뒤 `signup_pending_at`이 남은 행을 NULL로 바꾼다. 그러지 않으면 그 신규는 관리자 목록에 없고 승인도 409라 하루 뒤 지워질 때까지 갇힌다.
- 동의 커밋과 토큰 갱신이 겹치면 옛 클레임이 든 AT가 나올 수 있다. ui는 403 `CONSENT_REQUIRED`인데 `/me`의 `consent`가 null이면 토큰을 한 번 갱신한다.
- 차단(`shared.platform.security`): AT에 `consent=SIGNUP`이 있거나 `consent=EXISTING`의 `consentDueAt`(epoch 초)이 지났으면 `JwtAuthFilter`가 403 ProblemDetail `CONSENT_REQUIRED`로 끝낸다(역할·승인보다 먼저, 관리자·SSE 포함). 열어 둘 경로는 `SecurityRoutePolicy.consentExemptMatchers`에 적은 것뿐이다(`SecurityRouteTableTest`). DB를 읽지 않고 클레임과 시각만 본다. 이 필터를 `@Import`하는 슬라이스는 `FixedClockTestConfig`도 필요하다
