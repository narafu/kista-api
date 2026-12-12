## com.kista.tradingcore.broker

Spring Modulith 모듈(CLOSED) — Meritz/Toss/Mock 증권사 연동. "domain"·"port"·"application" 3개 NamedInterface 공개, adapter/out은 비공개. 벤더별 사양·실측은 `docs/agents/vendors/<벤더>.md`(해당 어댑터 디렉토리 작업 시 자동 로드).

### 경계 규칙
- 벤더 전용 모델(`domain.model.toss/meritz`)은 broker 밖에서 쓰지 않는다 (가드: `HexagonalArchitectureTest.vendor_models_must_not_leak_outside_broker`). 새 소비자가 벤더 값이 필요하면 `domain/model`에 벤더 중립 타입을 신설한다.
- broker는 `Account`를 참조하지 않는다 — 포트는 `BrokerAccountRef`를 받고 변환은 `Account.toBrokerRef()` 한 곳이 맡는다.
- 소비자는 `BrokerApiException`(벤더 중립 상위 타입) 하나만 catch하고 `BrokerProblemDetails`가 503으로 매핑한다. `BrokerApiException.isRejection(e)`는 "증권사가 접수하지 않았음이 확실"일 때만 true — I/O·타임아웃·Toss 409 `request-in-progress`는 결과 불명이라 재전송하면 이중 주문이 될 수 있다. 판정 SSOT는 `BrokerApiException.isRejection(Throwable)`.
- 취소 결과 `CancelOutcome`: 이미 종결된 주문(ALREADY_FILLED/ALREADY_CANCELED)은 예외가 아니라 반환값이다. Toss는 409 + error.code, Meritz는 취소 전 원주문 잔량 조회로 판정한다. 소비자는 switch 식으로 전 상수를 다룬다.
- 브로커 호출 실패 정책(`wrap`/`tryGet`)은 `constraints.md` "파라미터 개수·브로커 호출 실패 정책".

### BrokerRouter
- 공통 6개 Port(Portfolio/Margin/SellableQuantity/BrokerOrderCorrection/Execution/BrokerPrice)를 `account.broker()`로 고른 `BrokerCapabilities` 묶음(record, `port/output`)에 위임한다. 묶음은 벤더 Config의 `@Bean`(`TossConfig.tossCapabilities`·`MeritzConfig.meritzCapabilities`·`MockBrokerConfig.mockCapabilities`)이고, 벤더 API 클래스(`TossHoldingsApi`·`MeritzTradingApi` 등)가 Port를 직접 구현한다 — 위임만 하던 `*BrokerAdapter` 파사드는 04 단계 E에서 지웠다. 같은 증권사 묶음이 둘이면 기동 시 실패한다.
- 소비처는 Port 인터페이스를 그대로 주입한다 — `@Primary`가 Router를 고른다. 신규 브로커는 Port를 구현한 API 클래스와 `BrokerCapabilities` 빈 하나만 추가하면 되고 Router·switch는 고치지 않는다. 벤더 API도 같은 Port 타입 빈이라, Port를 `List`로 주입하면 Router와 벤더 API가 함께 모인다(현재 그런 소비처 없음). 미등록 브로커는 400.
- 주문 경로의 현재가는 `BrokerPricePort.currentPrices(account, tickers)` 하나다. `BrokerRouter`가 그 계좌 증권사로만 보낸다(Mock 계좌만 공용 시세 `latestPrices` — Mock은 증권사가 없다. Toss는 계좌 토큰 `/api/v1/prices`, `vendors/toss.md`). `BrokerCredentialException`은 항상 전파한다.
- 공용 시세 `MarketDataClient`(`adapter/out/marketdata`, 타입 단위 NamedInterface `marketdata`, 인터페이스 없음, 공급자 Alpaca): `latestPrices`(iex·지연 통합 중 더 늦은 체결)·`latestCloses`/`requireLatestClose`(전일 종가)·`confirmedBars`/`requireConfirmedClose`(확정 일봉)·`closesBefore`·`dailyCandles`(`DailyCandleQuery`, 조정 RAW·SPLIT·ALL). 날짜 인자는 미국 세션일(KST 거래일 변환은 호출부의 `MarketCalendarPort.usSessionDateOf`). `closesBefore`는 뉴욕 16:16 전에는 그 뉴욕 당일 봉을 고르지 않고(미정산 봉 제외) 결과를 정산 시각까지만 캐시한다. 전송 오류는 `MarketDataApiException`(`BrokerApiException` 하위, 라벨 "시세")이라 503 `BROKER_UNAVAILABLE`로 나간다. 소비처: 전일 종가·확정 종가·등록·미리보기·롤오버·DCA 지표(`adjustment=all`)·차트(RAW, 개수 1~600)·백테스트(SPLIT)·통계 `GET /prices`·원장 합산. 예외: 리버스모드 별지점은 일봉 종가를 쓴다(실패 시 원장 행 평균, `trading-formulas.md` 1-7).
- 공용 환율 `FrankfurterExchangeRateClient`(같은 `marketdata` NamedInterface, 인터페이스 없음, 공급자 Frankfurter `api.frankfurter.dev/v1`, 키 없음): `usdKrw()`가 `ReferenceExchangeRate(rate, rateDate, source="FRANKFURTER")`를 돌려주고 `TtlResultCache`로 1시간 캐시한다(ECB 영업일 1회 갱신, 실패·0 이하는 예외·미캐시). 호출자가 실패를 흡수한다: 벤치마크는 null, 토스 잔고(`TossHoldingsApi.getPresentBalance`)는 rate 0(원화 환산 생략)+warn. 체결·주문 환산에는 쓰지 않는 참고 환율이다.

### 어댑터 메모
- `MockSimulationDataPort`는 데이터를 필요로 하는 broker가 정의하고 가진 trading이 구현하는 포트 역전이다(broker는 trading 타입을 참조할 수 없다).
- Mock 체결 판정은 trading `FillSimulator`를 재구현한 것이다(broker→trading 참조 불가). 시세는 공용 시세(`MarketDataClient`)와 `usSessionDateOf`를 쓰며, 확정 일봉이 없으면 `getExecutions`가 예외를 던진다(현재가로 대체하지 않는다).
- 토큰 제거(`AccountTokenEvictionPort`)는 브로커 무관 호출이고 구현은 `BrokerTokenPersistenceAdapter`다 — `broker_tokens`(Meritz) 행을 하드 삭제하며 호출자 트랜잭션에 합류한다. Toss는 client_id 키 메모리 캐시(`TossTokenCache`)라 계좌 단위로 지울 것이 없다(→ `vendors/toss.md` "토큰·인증").
- `adapter/out/internal`: `TokenCoordinator`(계좌 UUID 키 발급/복구 계약)의 구현은 Meritz `DbTokenCoordinator`(JVM-local 더블체크락 + `broker_tokens`)뿐이다. Toss `TossTokenCache`는 재발급이 이전 토큰을 무효화해 client_id 키라 이 계약을 구현하지 않고 중첩 타입만 공유한다. 메리츠를 메모리 캐시로 옮기고 `broker_tokens`를 지우는 일(04 D-2 본문)은 "연속 발급이 같은 토큰을 돌려준다"를 실계좌로 다시 확인한 뒤 한다(04 11절 기본값 — `vendors/meritz.md`).
- 공용 일봉 차트는 root `MarketHolidayService`가 `MarketDataClient.dailyCandles`를 직접 호출한다(내부 HTTP 없음). 증권사 키 무효(`BrokerCredentialException`)만 root가 `CandleUnavailableException`(503)으로 바꾸고 `BrokerApiException`은 `BrokerProblemDetails`가 보고·503 처리한다.
- DCA 규칙: 일봉 페이징·Toss 캡가/0.01 → `vendors/toss.md`.
- 브로커별 분기가 필요하면 `account.broker() == Broker.TOSS`처럼 직접 비교한다
