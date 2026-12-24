## com.kista.tradingcore.calendar

com.kista.tradingcore.calendar/ ← Spring Modulith 모듈(CLOSED, ID `calendar`, 구 marketcalendar) — 미국 시장 휴장일 캘린더·세션·거래일 계산. 타입 단위 "api" 하나(`SessionTradeDates`·`UsTradeDates`, `MarketCalendarPort`·`MarketSessionTimes`는 propagate로 함께 공개)와 `events`(`MarketCalendarChangedEvent`), 나머지 service·adapter internal
  domain/model/       ← MarketSessionTimes(실제 개장·마감 Instant + KST 거래일 전환 규칙 `nextTradeDate`, 휴장일은 04:30 KST)/MarketCalendarTradingDay(Alpaca 원본 뉴욕 현지 일자·시각)/`UsTradeDates`
  application/service/ ← `SessionTradeDates`(public, `@NamedInterface("api")` — trading·root market·stats가 쓰는 다음 거래일 계산이라 모듈 밖에 공개)
    - `MarketCalendarRefreshService`(internal): 적재 여부 판정, Alpaca 조회, 저장을 잇는다. 외부 HTTP가 끼어 `@Transactional`을 붙이지 않고 조회·검증이 끝난 뒤에만 Store가 자기 트랜잭션으로 저장한다
  application/port/output/ ← MarketCalendarPort
  (web 어댑터 없음 — root `MarketHolidayService`가 `MarketCalendarPort`·`MarketSessionTimes.nextTradeDate`를 직접 호출해 `/api/market/{holidays,session}`을 조립한다. `tradeDateKst`는 그 날짜 실제 마감 30분 전 경계, 휴장일은 04:30 폴백 — `SessionTradeDates`와 같은 규칙, 캘린더 미적재면 `findSession` 예외로 실패)
  adapter/in/schedule/ ← MarketCalendarRefreshScheduler(크론·락·작업 이름만)
    - 초기 적재(`ApplicationReadyEvent`, 향후 3년 + 휴장일 보유 기존 연도 중 휴장일 또는 연 전체 세션 행이 빠진 연도 — 연도별 실패는 모아서 보고)와 일간(매일 12:00 KST, 이번 달·다음 달)·연간(1월 1일 00:00 KST) 갱신 크론은 `@ConditionalOnWorkerRole`로 게이팅된다. 기동 적재는 빠진 연도만 받는다 — 이미 적재된 연도의 변경(임시 휴장 등)은 재기동이 아니라 일간 갱신이 하루 안에 반영한다
  adapter/out/alpaca/  ← AlpacaCalendarAdapter/AlpacaConfig/AlpacaProperties — benchmark판과 빈 이름 충돌 방지를 위해 calendar판만 `marketAlpacaConfig`/`marketAlpacaRestClient`로 개명
  adapter/out/persistence/ ← `MarketCalendarStore`(애그리게이트 Store, 02 T2 시범 — `MarketCalendarPort` 구현 + 갱신 쓰기 메서드를 `MarketCalendarRefreshService`가 직접 주입) 뒤에 Entity·JpaRepository 모두 package-private
    - `trading_ref.us_market_sessions`(V20): 수집 범위의 **모든 날짜** 행(거래일은 `open_at`·`close_at` timestamptz, 휴장·주말은 둘 다 null) — 행 없음=미적재와 휴장을 구분한다. Alpaca `open`/`close`(뉴욕 현지)를 어댑터가 `TimeZones.NY`로 Instant 변환하고, 원본 전체를 검증한 뒤에만 휴장일·세션을 같은 트랜잭션에서 교체한다(`replaceSessionsByYear/Month`). 이미 적재된 오늘 이후 날짜의 개장 여부·시각이 바뀌면 `MarketCalendarChangedEvent`로 관리자에게 알린다 — 일부 거래일이 빠진 응답은 휴장과 구별할 수 없어 저장은 막지 않는다. 잘못 바뀐 날은 다음 일간 갱신 전에 되돌릴 API가 없으므로 개장 전에 두 테이블(세션 시각, 휴장일 행)을 함께 고친다 — 매시 :05 보정이 예약을 다시 건다
    - `MarketCalendarPort.findSession(KST 거래일)`: 거래일이면 실제 세션, 휴장이면 empty, **미적재·검증 실패는 `IllegalStateException`**(마감 시각을 추정하지 않는다 — 마감 예약·접수는 fail-closed). `isMarketOpen`은 기존대로 휴장일 테이블 기준
