## com.kista.tradingcore.broker

Spring Modulith 모듈(CLOSED) — Meritz/Toss/Mock 증권사 연동. 타입 단위 "api" 하나만 공개(바깥이 쓰는 포트 9개·`BrokerCallGuard`·`BrokerConnectionTesters`·`MarketDataClient`·`FrankfurterExchangeRateClient`·벤더 중립 값 객체), 나머지 internal. 벤더별 사양·실측은 `docs/agents/vendors/<벤더>.md`(해당 어댑터 디렉토리 작업 시 자동 로드).

### 경계 규칙
- 벤더 전용 모델(`domain.model.toss/meritz`)은 broker 밖에서 쓰지 않는다 (가드: `HexagonalArchitectureTest.vendor_models_must_not_leak_outside_broker`). 새 소비자가 벤더 값이 필요하면 `domain/model`에 벤더 중립 타입을 신설한다.
- broker는 `Account`를 참조하지 않는다 — 포트는 `BrokerAccountRef`를 받고 변환은 `Account.toBrokerRef()` 한 곳이 맡는다.
- 소비자는 `BrokerApiException`(벤더 중립 상위 타입) 하나만 catch하고 `BrokerProblemDetails`가 503으로 매핑한다. `BrokerApiException.isRejection(e)`는 "증권사가 접수하지 않았음이 확실"일 때만 true — I/O·타임아웃·Toss 409 `request-in-progress`는 결과 불명이라 재전송하면 이중 주문이 될 수 있다. 판정 SSOT는 첫 전송이 `BrokerApiException.isRejection(Throwable)`, 같은 멱등키 재요청이 `isOrderRefusal`(주문 내용 거부 응답만)이다.
- 취소 결과 `CancelOutcome`: 이미 종결된 주문(ALREADY_FILLED/ALREADY_CANCELED)은 예외가 아니라 반환값이다. Toss는 409 + error.code, Meritz는 취소 전 원주문 잔량 조회로 판정한다. 소비자는 switch 식으로 전 상수를 다룬다.
- 브로커 호출 실패 정책(`wrap`/`tryGet`)은 `constraints.md` "트랜잭션과 외부 호출".

### BrokerRouter
- 공통 6개 Port(Portfolio/Margin/SellableQuantity/BrokerOrderCorrection/Execution/BrokerPrice)를 `account.broker()`로 고른 `BrokerCapabilities` 묶음(record)에 위임한다. 묶음은 벤더 Config의 `@Bean`이고 벤더 API 클래스가 Port를 직접 구현한다(파사드 없음). 같은 증권사 묶음이 둘이면 기동 실패.
- 소비처는 Port 인터페이스를 그대로 주입한다 — `@Primary`가 Router를 고른다(벤더 API도 같은 Port 빈이라 `List<Port>` 주입은 금지). 신규 브로커는 API 클래스와 묶음 빈만 추가한다. 미등록 브로커는 400.
- 주문 경로의 현재가는 `BrokerPricePort.currentPrices(account, tickers)` 하나다. `BrokerRouter`가 그 계좌 증권사로만 보낸다(Mock 계좌만 공용 시세 `latestPrices` — Mock은 증권사가 없다. Toss는 계좌 토큰 `/api/v1/prices`, `vendors/toss.md`). `BrokerCredentialException`은 항상 전파한다.
- 공용 시세 `MarketDataClient`(`adapter/out/marketdata`, 타입 단위 "api", 인터페이스 없음, 공급자 Alpaca): `latestPrices`(iex·지연 통합 중 더 늦은 체결)·`latestCloses`/`requireLatestClose`(전일 종가)·`confirmedBars`/`requireConfirmedClose`(확정 일봉)·`closesBefore`·`closesOn`(그날 봉만)·`requireSplitAdjustedClose`·`dailyCandles`(`DailyCandleQuery`, 조정 RAW·SPLIT·ALL). 종가 0·없음은 값 없음. 날짜 인자는 미국 세션일(KST 거래일 변환은 호출부의 `MarketCalendarPort.usSessionDateOf`). `closesBefore`는 뉴욕 16:16 전에는 그 뉴욕 당일 봉을 고르지 않고(미정산 봉 제외) 결과를 정산 시각까지만 캐시한다. 전송 오류는 `MarketDataApiException`(`BrokerApiException` 하위, 라벨 "시세")이라 503 `BROKER_UNAVAILABLE`로 나간다. 소비처: 전일 종가·확정 종가·등록·미리보기·롤오버·DCA 지표(`adjustment=all`)·차트(개수 1~600은 SPLIT, 기간은 RAW)·백테스트(SPLIT)·통계 `GET /prices`·원장 합산. 예외: 리버스모드 별지점은 일봉 종가를 쓴다(실패 시 원장 행 평균, `trading-formulas.md` 1-7).
- 주식분할용: `corporateSplits`(공시, 실패는 예외)·`probeSplits`(캐시·보정 없는 RAW·SPLIT 종가)·`overrideUnadjusted`(분할일 전 SPLIT·ALL 봉을 나눈다, 메모리 전용). 주문 경로는 시세를 따로 캐시하지 않는다.
- 공용 환율 `FrankfurterExchangeRateClient`(타입 단위 "api", 인터페이스 없음, 공급자 Frankfurter `api.frankfurter.dev/v1`, 키 없음): `usdKrw()`가 `ReferenceExchangeRate(rate, rateDate, source="FRANKFURTER")`를 돌려주고 `TtlResultCache`로 1시간 캐시한다(ECB 영업일 1회 갱신, 실패·0 이하는 예외·미캐시). 호출자가 실패를 흡수한다: 벤치마크는 null, 토스 잔고(`TossHoldingsApi.getPresentBalance`)는 rate 0(원화 환산 생략)+warn. 체결·주문 환산에는 쓰지 않는 참고 환율이다.

### 어댑터 메모
- `MockSimulationDataPort`는 데이터를 필요로 하는 broker가 정의하고 가진 trading이 구현하는 포트 역전이다(broker는 trading 타입을 참조할 수 없다).
- Mock 체결 판정은 stats `FillSimulator`를 재구현한 것이다(broker→stats 참조 불가). 캡을 단 DCA 매수는 실제 접수 방식대로 MOO=LIMIT, MOC=LOC로`LIMIT_VWAP`은 마감 30분 전 접수라 둘 다 장중 터치가 아닌 종가로 판정한다. 시세는 공용 시세(`MarketDataClient`)와 `usSessionDateOf`를 쓰며, 확정 일봉이 없으면 `getExecutions`가 예외를 던진다(현재가로 대체하지 않는다).
- 토큰 제거(`AccountTokenEvictionPort`, 구현 `BrokerTokenStore`)는 `broker_tokens`(Meritz) 행을 호출자 트랜잭션 안에서 지운다. Toss는 client_id 키 메모리 캐시라 지울 것이 없다(`vendors/toss.md`).
- `adapter/out/internal`: 계좌 키 토큰 캐시 `DbTokenCoordinator`(더블체크락 + `broker_tokens`)는 Meritz용이다. Toss `TossTokenCache`는 client_id 키라 `IssuedToken`·`RecoveredToken`만 함께 쓴다. 메리츠 메모리 전환·`broker_tokens` drop은 실계좌 연속 발급 확인 뒤(04 11절).
- 공용 일봉 차트는 root `MarketHolidayService`가 `MarketDataClient.dailyCandles`를 직접 호출한다(내부 HTTP 없음). 증권사 키 무효(`BrokerCredentialException`)만 root가 `CandleUnavailableException`(503)으로 바꾸고 `BrokerApiException`은 `BrokerProblemDetails`가 보고·503 처리한다.
- DCA 규칙: 일봉 페이징·Toss 캡가/0.01 → `vendors/toss.md`.
- 브로커별 분기가 필요하면 `account.broker() == Broker.TOSS`처럼 직접 비교한다
