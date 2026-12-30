## 토스증권 API

**공식 문서**: https://developers.tossinvest.com/docs

응답 구조·파라미터 명세·오류 코드는 공식 문서가 SSOT. 아래는 kista 코드베이스에 특화된 패턴과 주의사항만 기록.

### 어댑터 구조

클래스 구성(아래). `TossHttpClient`는 package-private 공통 헤더 처리이고 `TossConfig`의 `tossRestClient` 빈을 쓴다.

- 구성: adapter/out/toss/   ← TossHttpClient/TossConfig/TossAuthApi/TossHoldingsApi/TossOrderApi/TossPriceApi/TossResponseParser/TossResult
- TossTokenCache(계좌 access token 메모리 캐시 — client_id(appKey) 키, JVM-local 키별 락, 만료 5분 전 폐기, 최근 발급 2초 보호 구간)
- TossHoldingsApi(Portfolio·Margin·SellableQuantity)·TossOrderApi(BrokerOrderCorrection·Execution)·TossPriceApi(BrokerPrice)가 Port를 직접 구현하고, `TossConfig.tossCapabilities`가 `BrokerCapabilities` 묶음으로 등록한다
- Toss 공용 시세·환율 경로는 없다(계좌 토큰만 쓴다). 공용 환율은 Frankfurter, DCA 일봉은 공용 시세(`MarketDataClient.dailyCandles`)다.
- DCA 주문 가격: Toss: 매수는 캡가(지정가) 기준으로 보정하고, 매도는 0.01 규칙을 적용한다.

### 계좌번호 포맷

- `XXX-XX-XXXXXX` (하이픈 포함). Toss 호출은 `accounts.broker_account_code`(accountSeq)를 헤더에 쓴다(`TossHttpClient.buildHeaders`)

### 토큰·인증

- Toss는 같은 client_id로 재발급하면 이전 토큰을 즉시 무효화한다(스펙 auth "client 당 유효한 access token은 1개"). 그래서 계좌 access token 캐시는 계좌 UUID가 아니라 **client_id(appKey) 키** 메모리 캐시 `TossTokenCache`다(04 D-2, 2026-12-12). Toss 호출은 단일 인스턴스 kista-worker(엔진)에서만 일어난다는 전제(05 단계 A)라 분산 lease·fencing 없이 키별 `ReentrantLock` 더블체크로 동시 발급을 막는다. Redis도 PostgreSQL `broker_tokens`도 쓰지 않는다(`broker_tokens`는 Meritz 전용).
- 캐시 항목은 발급 시각과 만료 시각(OAuth `expires_in` − 5분)을 갖는다. `expires_in`이 5분 이하면 `TossApiException`(503)으로 거부한다. 재시작하면 비어 있어 client_id마다 첫 호출이 1회 재발급한다(배포 뒤 첫 개장 배치에서 토큰 발급 로그가 계좌당 1회인지 본다).
- `TokenCoordinator`(UUID 키) 계약은 구현하지 않고 중첩 타입(`TokenIssuer`·`IssuedToken`·`RecoveredToken`)만 공유한다(→ `modules/tradingcore/broker.md`의 `adapter/out/internal` 항목).
- **연결 테스트(B7)**: `verifyAccount`·`verifyCredentials`도 같은 client_id로 발급하므로 이미 등록된 계좌의 키라면 운영 토큰이 무효가 된다. `TossTokenCache.issueForVerification`이 발급·캐시 저장을 client_id 락 안에서 해, 배치의 401 복구가 그 사이 재발급해 검증 토큰을 무효화하지 못하게 한다. 계좌 조회는 락을 푼 뒤 한다 — 락 안에 두면 같은 키의 배치 복구가 외부 호출 두 번(최악 ~26초) 동안 멈춰 개장 주문이 늦어진다. 락이 풀린 뒤의 복구는 ①이라 재발급하지 않으므로 검증 토큰은 그대로 유효하고, 배치가 기다리는 시간은 자기 재발급과 같은 발급 1회다. 다음 API 호출은 재발급 없이 그 토큰을 쓴다(진행 중이던 호출의 401은 아래 복구 ①이 새 토큰으로 이어 간다). 만료가 5분 이하라 캐시할 수 없으면 검증은 계속하고 무효가 된 이전 토큰만 캐시에서 뺀다. 연결 테스트 API(`AccountController`)는 `com.kista.tradingcore`라 worker에서 돌아 캐시를 공유한다.
- 계좌 키 교체·계좌 삭제·탈퇴(`AccountTokenEvictionPort`)는 Toss 캐시를 건드리지 않는다. 새 appKey는 새 캐시 키이고, 같은 appKey에 secret만 바뀌어 옛 토큰이 거절되면 401 복구가 재발급한다. 삭제된 계좌의 캐시 항목은 만료로 버려진다.
- web 프로세스가 Toss를 직접 부르는 경로(탈퇴 시 `TradingUserCascadeListener`의 미체결 취소)는 web JVM에서 따로 발급해 worker 캐시 토큰을 무효화한다. worker의 다음 호출 401을 복구가 1회 재발급으로 흡수한다. 05 8절 단계 C(웹에서 브로커 호출)는 이 메모리 캐시와 맞지 않으니 그 전제로 다시 설계한다.
- 401 복구 `TossTokenCache.recover(clientId, rejectedToken, issuer, forceReissue)` — 락 안에서 판정한다. ① 캐시 토큰이 거절된 토큰과 다르면(다른 스레드·연결 테스트가 이미 넣음) 그 토큰을 `freshlyIssued=false`로 준다 — `TossHttpClient`가 백오프를 생략한다. ② 같은 토큰이고 발급 2초 안이며 `forceReissue=false`면 전파 지연으로 보고 같은 토큰을 `freshlyIssued=true`로 준다(백오프 뒤 재시도). ③ 그 밖(캐시 없음·만료·보호 구간 지남·`forceReissue`)은 실제 재발급(`freshlyIssued=true`).
- **`forceReissue` 에스컬레이션**: `TossHttpClient`는 **같은 rejectedToken이 연속으로 다시 거절되면**(직전 보호 구간 대기가 전파 지연을 해소하지 못했다는 뜻) 이 플래그를 세운다 — 진짜 불량 토큰이 보호 구간(2초) 내내 재시도만 소진하고 확정 실패하던 문제를 막는다.
- `TossHttpClient`는 **매 401마다** 캐시에 복구를 재조회한다(백오프 300ms→600ms→900ms, 누적 1800ms, 최대 3회 재시도) — 갓 재발급된 토큰이 Toss 리소스 서버에 즉시 반영되지 않아 재시도 직후에도 401이 나는 경우에 대응. 헤더 빌더 내부에서 토큰을 재조회하지 말고, `executeWithRetry`가 고정한 시도별 토큰을 사용해야 한다. 정상 리소스 API 호출은 직렬화하지 않는다(락은 발급·복구 판정만 감싼다).
- 토큰 발급·계좌 조회 실패 분류(`TossAuthApi`): 400·401·403만 `BrokerCredentialException`(422), 429는 `BrokerRateLimitException`, 5xx·통신 실패·토큰 없는 응답은 `TossApiException`(503). 자격증명 오류는 전략·계좌 삭제를 막지 않으므로 일시 장애를 섞지 않는다.
- 계좌 API(`get`/`post` — 주문 등)는 429를 재시도하지 않고 `executeWithBackoffRetry`가 `BrokerRateLimitException`(429, 확정 거절)으로 변환한다.

### 날짜 처리

- `TossOrderApi.fetchExecutions()`: Toss는 **주문 접수일(KST)** 기준 날짜 필터링 — 변환 없이 KST 날짜 그대로 전달
- **`queryFrom = from - 1일`**: 거래일 D 주문은 D-1 저녁에 접수되므로 1일 앞당겨 조회한 뒤, 체결의 거래일로 재필터링
- **체결 거래일 = `filledAt`의 뉴욕 일자 + 1일**(`calendar`의 `UsTradeDates.toKstTradeDate`, 메리츠와 같은 규칙): KST 경계는 서머타임 13:00 / 표준시 14:00이라 프리마켓~애프터마켓 체결이 모두 같은 거래일에 묶인다. KST 달력일을 쓰면 D-1 22:00 이후 장중 체결이 D-1로 잡혀 `getExecutions(D, D)`에서 빠졌다. 한계: 토스 주간거래(KST 낮) 체결도 같은 규칙으로 분류되지만 kista 주문은 DAY/CLS만 써서 해당 없음. 실계좌 `filledAt` 오프셋 표기는 미실측
- **Toss API**: 주문 접수일(KST) 기준, 변환 없음. `TossOrderApi.fetchExecutions()`는 전날 저녁 선접수 대응으로 `queryFrom = from - 1일` 조회 후, `filledAt`의 뉴욕 일자(US 세션일)를 `UsTradeDates.toKstTradeDate`로 바꾼 KST 거래일로 재필터(KST 달력일을 쓰면 D-1 22:00 이후 장중 체결이 D에서 빠진다).

### 판매 가능 수량 — 보유 수량 사용
- `SellableQuantityPort` 계약은 "미체결 매도를 빼지 않은 보유 수량"(Mock 최신 포지션과 동일)이고, 소비처(수동 SELL 검증 등 — 주식 DCA는 원장 기준이라 더는 쓰지 않음)가 DB PLANNED/SUBMITTING/PLACED SELL 예약을 직접 뺀다
- Toss `/api/v1/sellable-quantity`는 미체결 매도를 이미 뺀 순수량이다 — 2026-10-17 실계좌 실측: SOXL 보유 30·미체결 매도 1주 → 29(취소 후 30). 그대로 쓰면 PLACED SELL을 이중 차감해 매도 배정이 줄어든다. 그래서 `TossHoldingsApi.getSellableQuantity`는 `/api/v1/holdings`의 `quantity`를 쓴다.
- 한계: kista 밖에서 낸 미체결 매도는 총량 기준에서 빠지지 않아 배정이 과다할 수 있고, 그 경우 증권사가 접수를 거절한다

### 주문 멱등키 (clientOrderId)
- `TossOrderApi.place`는 `OrderInstruction.clientOrderId`(= `orders.id` UUID 문자열, 36자 — 허용 패턴 `^[a-zA-Z0-9\-_]+$`·최대 36자 안)를 body에 싣는다. 공식 스펙(`OrderCreateRequest.clientOrderId`·FAQ): 10분 내 같은 키·같은 내용 재요청은 원 주문 결과를 재반환, 원 요청 처리 중이면 409 `request-in-progress`(결과 불명으로 분류), 내용이 다르면 422 `idempotency-key-conflict`. 10분이 지나면 같은 키도 새 주문이다
- 주문 목록·상세 응답(`Order` 스키마)에는 `clientOrderId`가 없어 사후 조회가 안 된다 — 잔류 SUBMITTING 대사(`OrderSubmissionReconciler`)는 선점 후 2~9분 창에서만 같은 키 재요청으로 원 주문번호를 회수한다(workflow-orders.md "PLANNED 상태 전이 경합")
- 2026-10-17 실계좌 실측: 같은 키·같은 내용 재요청 → 같은 `orderId` 재반환(200), 같은 키·다른 내용 → 422 `idempotency-key-conflict`(본문 gzip). 409 `request-in-progress`는 공식 openapi.json 응답 예시로 확인

### 현재가 — TossPriceApi

- **토스 계좌의 현재가는 계좌 토큰 `/api/v1/prices`다**(`TossPriceApi.currentPrices`, 계좌 헤더 `X-Tossinvest-Account` 전송, 캐시 없음). Q-13: 2026-11-21 운영에서 계좌 토큰으로 읽기 전용 확인 — 토큰 200, `GET /api/v1/prices?symbols=SOXL,TQQQ` 200(계좌 헤더 유무 모두). 응답 `{"result":[{"symbol","timestamp","lastPrice","currency"}]}`. 응답에 없는 종목은 결과 Map에서 빠진다(키 부재 = 그 종목 실패).

### 매수 가능 금액 — 달러 현금만
- `GET /api/v1/buying-power?currency=USD`의 `cashBuyingPower`는 달러 현금만이다. 메리츠(원화 자동 환전, `vendors/meritz.md` 주문가능금액)와 달리 원화를 환산해 넣지 않는다. `currency=KRW`는 원화 현금을 따로 준다. 2026-12-30 실계좌 실측: 원화만 있는 계좌의 KISTA 계좌 상세(이 두 호출)에서 USD는 0에 가깝고 KRW는 원화 현금이 따로 나왔다.
- 그래서 토스 계좌는 매수할 만큼 달러로 미리 환전해 둬야 한다. `TossHoldingsApi.getUsdBuyableAmount`가 이 USD 값이라, 원화만 있으면 원장 예수금이 충분해도 미리보기·개장 전 알림에 `ACCOUNT_CASH_SHORTFALL`이 뜨고, 매수는 토스가 아래 `insufficient-buying-power`로 거절한다(공식 FAQ `openapi.tossinvest.com/openapi-docs/faq.md`: Open API 주문은 자동환전을 지원하지 않는다. 실주문으로는 미실측). 원장까지 모자라면 `LEDGER_SHORTFALL`만 뜬다.
- 가용 예수금과 계좌 원장의 미배정 현금(`UnassignedCashCalculator`)도 이 USD 값에서 원장 합을 빼 계산하므로, 원화만 있으면 0 근처나 음수가 된다.

### 잔고 부족 거절 분류
- 주문 POST가 HTTP 422 + `error.code = insufficient-buying-power`이면 `TossApiException.isInsufficientFunds()`=true(확정 거절의 하위 분류, `TossHttpClient`가 판정). 출처: 공식 문서 `openapi.tossinvest.com/openapi-docs/overview.md`.
- 422 `insufficient-sellable-quantity`(SELL, 판매 가능 수량 부족)도 같은 `isInsufficientFunds()`로 분류한다. `idempotency-key-conflict` 등 다른 422 코드는 분류하지 않는다. 방향별 문구는 알림 어댑터가 정한다.

- 키 만료일 조회 API 없음 — 등록·교체 시점 + 1년(유효기간 1년), 사용자 입력 우선(`ApiKeyExpirySource.ESTIMATED`)
