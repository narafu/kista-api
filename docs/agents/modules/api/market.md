## com.kista.api.market

com.kista.api.market/    ← Spring Modulith 모듈(CLOSED, root 전용) — 공포탐욕지수(CNN/Crypto) 애그리게이트. 휴장일 캘린더는 `tradingcore.calendar`로 분리. 공개 NamedInterface 없음(바깥 소비자 없음), service·adapter는 internal
  domain/model/       ← FearGreedScore(0~100 검증·반올림)/FearGreedSource(CNN·CRYPTO)/FearGreedRating/FearGreedSnapshot — 비공개. 일봉은 trading-core `BrokerCandle`을 그대로 쓴다(own-type 복제 없음)
  application/port/output/ ← CnnFearGreedPort/FearGreedSnapshotPort — 비공개
  application/service/ ← internal — FearGreedQueryService/FearGreedService/MarketHolidayService(trading-core `MarketCalendarPort`·`MarketDataClient`를 직접 호출 — 내부 HTTP 없음, 컨트롤러는 `@EngineEndpoint`라 worker 경로)
    - 공포탐욕 소스별 경로: CNN은 `FearGreedScheduler`(KST 07:00/12:00/18:00)→`FearGreedService`가 `fear_greed_snapshots`에 저장하고 조회는 DB(비공식 엔드포인트라 장애 버퍼). 수집은 0~100 밖 점수를 거부하고(`FearGreedScore`), 등급 라벨이 없거나 모르면 점수 구간으로 정하며, 실패는 30초·2분 간격 재시도 뒤 예외로 올려 `SchedulerJobRunner` FAILED 알림 하나로 알린다(전용 실패 이벤트 없음). 응답 `timestamp`가 직전 저장보다 늦지 않으면 같은 값이라 저장을 건너뛰고(12:00·18:00·주말 재수집), 그 상태로 5일이 지나면 갱신 중단으로 보고 실패시킨다. `timestamp`가 없거나 해석 못 하면 예전처럼 저장한다 CRYPTO는 저장 없이 `FearGreedQueryService`가 포트 없이 구체 어댑터 `CryptoFearGreedAdapter`(public, 단일 구현이라 포트 금지 — constraints.md)로 alternative.me를 직접 조회해 `TtlResultCache`(정상 1시간 / 실패 1분, days 무관 단일 키. 해석할 수 없는 행은 건너뛰고 남는 행이 없을 때만 실패)로 캐시하고 days로 잘라 응답 — 실패는 빈 이력(crypto.current=null)으로 흡수해 CNN 응답을 막지 않는다. `days`는 1~365, 0=전체 기간(KST ISO 주 월~일별 마지막 값 1건으로 축약, 이번 주는 최신값 1건이라 `current`=실제 최신값), 그 외 400. 같은 시각 중복은 `(source, snapshot_date)` 유일 제약으로 없다. CRYPTO 외부 호출은 `limit=0`(전체) 하나로 days별로 잘라 쓴다
    - CRYPTO `Point.date`는 alternative.me 기준일 UTC 00:00(=KST 같은 날 09:00) — kista-ui가 KST 일자로 표시하므로 변환 없음. 코인 매매·DCA 조건용 공탐은 없다(대시보드 조회 전용)
    - DCA FEAR_GREED 조건의 최신 점수는 trading `FearGreedIndexPort`를 market `FearGreedLatestService`가 구현해 준다(포트 역전, `decisions.md` "feargreed 어댑터 한 벌로 합침"). `latest`(AT_OPEN)는 CNN을 1초 간격으로 두 번 시도하고, 실패하면 직전 미국 장 마감(16:00 뉴욕) 뒤 저장된 스냅샷, `afterLastClose`(AT_CLOSE)는 그 스냅샷만. 없으면 empty(DATA_UNAVAILABLE)
  adapter/in/web/     ← internal — FearGreedController/MarketHolidayController + dto/(FearGreedResponse/MarketSessionResponse(tradeDateKst·tradingDay)/TossCandleResponse)
  adapter/in/schedule/ ← FearGreedScheduler
  adapter/out/feargreed/ ← CnnFearGreedAdapter/CryptoFearGreedAdapter(포트 없음, 서비스가 직접 사용)/FearGreedConfig
  adapter/out/persistence/feargreed/ ← FearGreedSnapshotEntity + JpaRepository + PersistenceAdapter

- 캔들 응답 `sma20/50/120/200·rsi14`(`TossCandleResponse`): 응답 종가 기준(개수 조회=SPLIT, 기간 조회=RAW)이며 DCA(ALL)와 같은 `DcaIndicators` 코드·다른 입력이다. RSI 창 `DcaIndicators.CLOSE_WINDOW`(250)
- 공개 `GET /api/market/candles`는 배치와 Alpaca 키를 나눠 쓴다. `MarketHolidayService`가 허용 종목(전략 종목 + ui 차트 종목 `CHART_SYMBOLS`, 그 밖은 400)만 받고, 종목·조정 방식마다 최근 5년 창 하나를 캐시(정상 1시간·빈 결과 10분·실패 1분)해 기간·개수는 메모리에서 자른다. ui 차트에 종목을 더하면 api를 먼저 배포한다 (가드: `MarketCandleWindowTest`)
