# 주식분할 대응 1단계(api) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 매매 종목이 주식분할·병합되면 그 전략의 주문을 막고, 관리자가 원장을 한 번만 정확히 환산해 매매를 이어 가게 한다.

**Architecture:** 분할과 전략별 적용 기록을 테이블 두 개에 둔다. `SplitGuard`가 배치 계획·리포트 직전에 시세를 검사하고 `PENDING` 전략을 뺀다. 환산은 `StockSplitService.apply` 한 곳에서만 원장 행을 추가한다. 시세 조정 지연은 `MarketDataClient` 안에서 흡수해 네 전략이 같은 값을 본다.

**Tech Stack:** Java 25, Spring Boot 4, Spring Data JPA·JdbcTemplate, Flyway(PostgreSQL), JUnit 5·Mockito·AssertJ, Alpaca Market Data API

**Spec:** `docs/superpowers/specs/2026-12-27-stock-split-handling-design.md` (3판)

## Global Constraints

- 시작과 기준: 2026-12-27 사용자 지시로 바로 시작한다. 브랜치 `feat/stock-split-stage1`은 #43~#47과 그 앞 배포를 모두 품은 기준 병합 위에 있다. 배포는 #47 다음(2-13 제안)이고, 슬롯에서는 기준 병합 뒤의 고유 커밋만 새 패키지 이름으로 옮긴다.
- 이 계획의 파일 이름은 `origin/main` 2b08e5519f 기준이었다. 기준 병합에는 trading Store 통합(#27), 상세 테이블 접기(#28·#43), `VrRollover.decide`(#47), 알림 리스너 이동(#36), 파사드 삭제(#40)가 들어 있으므로 이름과 시그니처는 지금 코드에 맞춘다. 동작과 테스트 단언은 바꾸지 않는다.
- 마이그레이션은 trading V35 하나다(배포 대기열에 예약됨).
- 테스트는 전용 DB로 돌린다: `./gradlew test -Dkista.test-db-name=kistadb_split`, `./gradlew integration -Dkista.test-db-name=kistadb_split_it`. 공유 DB(`kistadb_test`·`kistadb_it`)에는 돌리지 않는다.
- 기준값: 비율 오차 1%, 증권사 현재가 ÷ 전일 종가 0.55·1.75, 최근 10개 세션, 조회 범위 10일 전~60일 뒤, 스케줄 09:30·14:30·19:30 KST, 로그 5거래일.
- `@Transactional` 안에서 외부 HTTP를 부르지 않는다. 증권사·시세 실패는 `BrokerCallGuard`를 쓴다.
- 현재 시각은 `Clock` 주입, 시간대는 `TimeZones`, 거래일 변환은 `MarketCalendarPort`만 쓴다.
- 금액 자릿수는 `Currency.USD.amountScale()`(가격)과 `AccountBalance.LEDGER_SCALE`(원장)을 쓴다. 숫자 `2`를 적지 않는다.
- 단일 구현 인터페이스를 만들지 않는다. Entity와 `*JpaRepository`는 package-private이고 `StockSplitStore`가 감싼다.
- SQL 테이블은 스키마를 붙인다. enum은 `VARCHAR(20)`, PK는 UUID v7, 마이그레이션은 추가만 한다.
- 새 코드에는 주석 규칙(필드 역할 한 줄, 로직 블록 앞 한 줄)과 로그 접두사(`[strategyId={}]`)를 지킨다.
- 커밋은 author `narafu <narafu@kakao.com>`, 한글 Conventional Commit. push하지 않는다.
- 문서·테스트·커밋에 실제 계좌, 전략 ID, 보유 수량을 적지 않는다. 실제 시세 파일을 넣지 않는다.

## Review Focus

1. **환산 직후 개장 배치에서 Alpaca가 아직 조정 전 값을 줄 때**: 전일 종가가 등록 비율로 나뉘어 주문이 정상으로 나가야 한다(Task 3·4).
2. **분할 전날 리포트가 실패한 상태로 분할일이 됐을 때**: 분할 전 체결을 보정하고 환산까지 갈 수 있어야 한다(Task 7·9).
3. **관리자가 반영 버튼을 두 번 누르거나 응답 유실로 다시 보낼 때**: 원장 행은 하나이고 두 번째는 400(`IllegalStateException`의 기존 매핑)으로 거절된다(Task 9).
4. **개장 주문이 나간 뒤 마감 배치에서 분할이 발견될 때**: 새 주문은 막고, 분할일 체결은 환산 뒤에만 원장에 들어가야 한다(Task 5·6).
5. **잘못 감지된 분할을 해제한 직후와 다음 날**: 시세 보정이 바로 풀리고, 같은 가격 비율이 보여도 다시 막히지 않아야 한다(Task 4·9).

## 파일 구조

`T` = `src/main/java/com/kista/tradingcore`, 테스트는 같은 패키지의 `src/test/java`.

| 파일 | 책임 |
|---|---|
| `T/trading/domain/model/SplitRatio.java`, `StockSplit.java`(+`Status`·`Source` 중첩 금지, 각각 `StockSplitStatus`·`StockSplitSource`), `SplitApplication.java`, `SplitApplicationStatus.java` | 값 타입 |
| `T/trading/domain/model/SplitConversion.java` | 환산 계산(순수) |
| `src/main/resources/db/migration-trading/V<다음>__stock_split.sql` | 테이블 두 개 |
| `T/trading/adapter/out/persistence/StockSplitStore.java`(+ package-private Entity·Repository) | 분할·적용 기록 저장소 |
| `T/broker/domain/model/CorporateSplit.java`, `SplitProbe.java` | Alpaca 응답 도메인 타입 |
| `T/broker/adapter/out/marketdata/MarketDataClient.java` | 공시 조회, 캐시 없는 RAW·SPLIT 조회, 비율 보정, 캐시 비움 |
| `T/trading/application/service/SplitPriceCheck.java` | 관측 비율 판정(순수) |
| `T/trading/application/service/SplitTimes.java` | 분할일의 발효·종료 시각과 첫 거래일 |
| `T/trading/application/service/SplitGuard.java` | 배치·리포트·원장 편집의 차단 판정 |
| `T/trading/application/service/PrivacySplitBasisCheck.java` | FIDA 기준표가 분할 기준인지(순수) |
| `T/trading/application/service/StockSplitService.java` | 등록·확정·해제·조회·환산·끝수 대금. 모듈 공개 api |
| `T/trading/application/service/StockSplitDetector.java`, `T/trading/adapter/in/schedule/StockSplitScheduler.java` | 하루 3회 공시·가격 점검 |
| `src/main/java/com/kista/api/ops/...` `AdminStockSplitController`, `AdminStockSplitService`, 요청·응답 DTO | 관리자 API와 감사 로그 |

---

### Task 1: 환산 계산

**Files:**
- Create: `SplitRatio`, `SplitConversion`, `StockSplitStatus`, `StockSplitSource`, `StockSplit`, `SplitApplicationStatus`, `SplitApplication`, `SplitValues`
- Test: `T/trading/domain/model/SplitConversionTest.java`

**Interfaces:**
- Produces:
  - `record SplitRatio(BigDecimal from, BigDecimal to)`. 둘 다 0보다 커야 하고 같으면 IAE. `BigDecimal divide(BigDecimal price)`는 `price × from ÷ to`(scale 10), `BigDecimal multiply(BigDecimal quantity)`는 `quantity × to ÷ from`, `boolean isReverse()`는 `to < from`
  - `record StockSplit(UUID id, StrategyTicker ticker, LocalDate exDate, @Nullable SplitRatio ratio, StockSplitSource source, @Nullable String externalId, StockSplitStatus status)`
  - `enum StockSplitStatus { DETECTED("처리 대상"), DISMISSED("해제") }`, `enum StockSplitSource { CORPORATE_ACTION("분할 공시"), PRICE_CHECK("시세 비교"), BROKER_PRICE("증권사 현재가"), ADMIN("관리자 등록") }`. 셋 모두 `getLabel()`을 둔다(`SplitApplicationStatus` 포함)
  - `record SplitValues(BigDecimal holdings, @Nullable BigDecimal avgPrice, @Nullable BigDecimal closingPrice)`
  - `record SplitApplication(UUID id, UUID strategyId, UUID stockSplitId, @Nullable UUID strategyCycleId, @Nullable UUID cyclePositionId, @Nullable BigDecimal cashInLieu, SplitApplicationStatus status, @Nullable SplitValues before, @Nullable SplitValues applied, @Nullable UUID appliedBy, @Nullable Instant appliedAt)`, `enum SplitApplicationStatus { PENDING("반영 대기"), APPLIED("반영 완료") }`. `before`와 `applied`는 `APPLIED`에서만 있다
  - `record SplitConversion(BigDecimal holdings, @Nullable BigDecimal avgPrice, @Nullable BigDecimal closingPrice, BigDecimal fraction)`, `static SplitConversion of(CyclePosition latest, SplitRatio ratio)`(`toPosition`은 쓰는 곳이 없어 지웠다. 행은 `StockSplitService`가 만든다)

- [ ] **Step 1: 실패하는 테스트 작성**

| 테스트 | 입력(보유·평단·종가·예수금, 비율) | 기대 |
|---|---|---|
| `이대일_분할` | 117, 100.01, 110.00, 500, 1→2 | 234, 50.01, 55.00, 예수금 500, 끝수 0 |
| `일대이_병합은_내리고_끝수를_남긴다` | 117, 10.00, 12.00, 500, 2→1 | 58, 20.00, 24.00, 끝수 0.5 |
| `삼대이_분할` | 11, 30.00, 33.00, 0, 2→3 | 16, 20.00, 22.00, 끝수 0.5 |
| `보유_0도_종가를_환산한다` | 0, null, 50.00, 500, 1→2 | 0, 평단 null, 25.00 |
| `종가_null은_null` | 10, 20.00, null, 0, 1→2 | 20, 10.00, null |
| `병합으로_보유가_0이_되면_평단은_null` | 1, 10.00, 12.00, 0, 2→1 | 0, null, 24.00, 끝수 0.5 |

반영으로 추가한 행의 사이클 ID와 예수금이 원래 행과 같은지는 `StockSplitServiceTest`가 본다.

- [ ] **Step 2: 실패 확인.** `./gradlew test --tests '*SplitConversionTest'` → 컴파일 실패
- [ ] **Step 3: 위 시그니처로 구현.** 가격은 `HALF_UP`, 수량은 `DOWN`
- [ ] **Step 4: 통과 확인.** 같은 명령 → PASS
- [ ] **Step 5: 커밋.** `feat(trading): 주식분할 환산 계산을 추가한다`

### Task 2: 테이블과 저장소

**Files:**
- Create: `V<다음>__stock_split.sql`, `StockSplitStore`, `StockSplitEntity`, `StockSplitJpaRepository`, `SplitApplicationEntity`, `SplitApplicationJpaRepository`
- Test: `T/trading/adapter/out/persistence/StockSplitStoreDbTest.java`

**Interfaces:**
- Consumes: Task 1의 타입
- Produces(`public class StockSplitStore`):
  - `StockSplit save(StockSplit split)`, `Optional<StockSplit> findById(UUID id)`, `List<StockSplit> findAll()`(분할일 내림차순)
  - `boolean insertIfAbsent(StockSplit split)`: (종목, 분할일)이 이미 있으면 false
  - `List<StockSplit> findByTickersSince(Collection<StrategyTicker> tickers, LocalDate exDateFrom)`: `DISMISSED` 포함
  - `int ensurePending(StockSplit split, Instant createdBefore)`
  - `Set<UUID> findPendingStrategyIds(Collection<UUID> strategyIds)`: `DISMISSED` 분할은 제외
  - `Optional<SplitApplication> findApplication(UUID splitId, UUID strategyId)`, `List<SplitApplication> findApplications(UUID splitId)`
  - `Map<StockSplit, SplitApplication> findAppliedByStrategyId(UUID strategyId)`
  - `void deletePending(UUID splitId)`: 분할일이 바뀌면 `PENDING`만 지운다
  - `boolean markApplied(SplitApplication applied)`: `PENDING`에서만 바꾸고 바뀌었는지 반환
  - `boolean recordCashInLieu(UUID applicationId, BigDecimal amount)`: `APPLIED`이고 비어 있을 때만

- [ ] **Step 1: `flyway-migration` 스킬로 마이그레이션 작성.** `ls`로 번호를 정하고, 미병합 브랜치의 번호(최고 V34)와 겹치지 않는지 배포 대기열에서 확인한다.
  - `trading_ref.stock_split`: `id uuid PK, ticker varchar(20) NOT NULL, ex_date date NOT NULL, from_quantity numeric(12,4), to_quantity numeric(12,4), source varchar(20) NOT NULL, external_id varchar(64), status varchar(20) NOT NULL, decided_by uuid, created_at, updated_at`. `uq_stock_split_ticker_ex_date`, `ck_stock_split_ratio`(둘 다 null이거나 둘 다 0보다 큼)
  - `trading.strategy_split_application`: `id uuid PK, strategy_id → trading.strategy ON DELETE CASCADE, stock_split_id → trading_ref.stock_split ON DELETE RESTRICT, strategy_cycle_id uuid, cycle_position_id → trading.cycle_position ON DELETE CASCADE, cash_in_lieu numeric(20,2), status varchar(20) NOT NULL, before_holdings numeric(20,8), before_avg_price numeric(20,2), before_closing_price numeric(12,2), applied_holdings numeric(20,8), applied_avg_price numeric(20,2), applied_closing_price numeric(12,2), applied_by uuid, applied_at timestamptz, created_at, updated_at`. `uq_strategy_split_application(strategy_id, stock_split_id)`. 반영 전후 값을 따로 저장하는 이유: 투자금·시드 수정(`updateBalance`)이 최신 포지션 행을 그 자리에서 고치므로 환산 행만으로는 반영 당시 값을 알 수 없다
- [ ] **Step 2: 실패하는 테스트 작성**
  - `ensurePending은_정지_시작전_전략을_포함하고_보관_삭제_분할일이후_전략을_뺀다`: ACTIVE, PAUSED, 시작예정일 미래, ARCHIVED, `deleted_at` 있음, `created_at >= createdBefore`, 다른 종목을 하나씩 넣는다. 앞의 3개만 생기고, 다시 부르면 0건이다.
  - `해제한_분할의_PENDING은_차단하지_않는다`: `DISMISSED`로 바꾸면 `findPendingStrategyIds`가 비어 있다.
  - `markApplied는_한_번만_true다`, `recordCashInLieu는_한_번만_true다`
  - `전략을_물리삭제하면_적용기록도_지워진다`
- [ ] **Step 3: 실패 확인.** `./gradlew test --tests '*StockSplitStoreDbTest'`
- [ ] **Step 4: 구현.** `ensurePending`은 `INSERT ... SELECT ... ON CONFLICT DO NOTHING` 한 문장이다. id는 다른 테이블이 쓰는 UUID v7 생성 방식을 따른다. 상태 변경은 조건부 UPDATE의 영향 행 수로 판정한다.
- [ ] **Step 5: 통과 확인** 후 `./gradlew test --tests 'com.kista.api.architecture.*'` → PASS
- [ ] **Step 6: 커밋.** `feat(trading): 주식분할과 전략별 적용 기록 테이블을 추가한다`

### Task 3: 시세 조회, 비율 보정, 캐시 정리

**Files:**
- Create: `CorporateSplit`, `SplitProbe`
- Modify: `MarketDataClient.java`, `T/trading/application/service/DcaPlanInputCollector.java`(`closeCache`와 `CandleKey` 삭제)
- Test: `MarketDataClientTest`, `DcaPlanInputCollectorTest`

**Interfaces:**
- Produces:
  - `record CorporateSplit(String externalId, StrategyTicker ticker, LocalDate exDate, BigDecimal oldRate, BigDecimal newRate)`
  - `record SplitProbe(NavigableMap<LocalDate, BigDecimal> raw, NavigableMap<LocalDate, BigDecimal> split)`
  - `List<CorporateSplit> MarketDataClient.corporateSplits(Collection<StrategyTicker> tickers, LocalDate from, LocalDate to)`: `next_page_token`을 끝까지 따라간다
  - `Map<StrategyTicker, SplitProbe> MarketDataClient.probeSplits(Collection<StrategyTicker> tickers, LocalDate usSessionDate)`: `usSessionDate` 이전 확정 10개 세션. 캐시를 읽지도 쓰지도 않는다
  - `void MarketDataClient.overrideUnadjusted(StrategyTicker ticker, @Nullable LocalDate exDate, @Nullable BigDecimal priceDivisor)`: null이면 해제. 호출마다 그 종목의 캐시를 비운다

- [ ] **Step 1: 공시 응답 형식 확인.** Alpaca 공식 문서에서 `forward_splits`·`reverse_splits`의 필드 이름(`old_rate`, `new_rate`, `ex_date`, `id`)을 확인하고 테스트의 고정 응답을 그 형식으로 만든다.
- [ ] **Step 2: 실패하는 테스트 작성**
  - `공시_조회는_분할과_병합을_합치고_다음_페이지를_읽는다`
  - `probe는_캐시를_쓰지_않는다`: 두 번 부르면 HTTP도 두 번
  - `보정을_등록하면_분할일_이전_SPLIT_ALL_봉만_나눈다`: 100.00인 봉에 `overrideUnadjusted(TQQQ, D, 2)`를 걸면 `closesBefore(D)`와 `dailyCandles(SPLIT·ALL)`는 50.00이고 시·고·저가도 나뉜다. RAW와 D 이후 봉은 그대로다
  - `보정_등록과_해제는_이미_캐시된_값을_버린다`: `closesBefore`와 `dailyCandles`를 먼저 부른 뒤 보정하면 다음 호출이 새 값이다
  - `DcaPlanInputCollectorTest`: `일봉을_자체_캐시하지_않는다`: 같은 세션에서 `collect`를 두 번 부르면 `dailyCandles`도 두 번 부른다. 자체 캐시를 고정하던 기존 테스트는 지운다
- [ ] **Step 3: 실패 확인.** `./gradlew test --tests '*MarketDataClientTest' --tests '*DcaPlanInputCollectorTest'`
- [ ] **Step 4: 구현.** 보정은 `fetchBars`의 결과에 한 번만 적용한다. `probeSplits`는 보정 전 값을 읽어야 하므로 내부 조회를 `fetchRawBars`(HTTP)와 `fetchBars`(보정 적용)로 나눈다. 캐시 비움은 `cache.invalidateIf`로 하고 `CacheKey`의 종목으로 고른다.
- [ ] **Step 5: 통과 확인** 후 커밋. `feat(broker): 분할 공시 조회와 조정이 늦은 시세의 비율 보정을 추가한다`

### Task 4: 가격 판정과 `SplitGuard`

**Files:**
- Create: `SplitPriceCheck`, `SplitTimes`, `SplitGuard`
- Test: `SplitPriceCheckTest`, `SplitTimesTest`, `SplitGuardTest`

**Interfaces:**
- Consumes: Task 2 `StockSplitStore`, Task 3 `probeSplits`·`overrideUnadjusted`
- Produces:
  - `SplitPriceCheck.Verdict check(SplitProbe probe, List<StockSplit> known, LocalDate usSessionDate)`, `sealed interface Verdict { record Normal(); record NotAdjustedYet(LocalDate exDate, BigDecimal divisor); record Unknown(LocalDate exDate, BigDecimal observedRatio); record NoData(); }`
  - `SplitTimes`(`@Component`): `Instant effectiveAt(LocalDate exDate)`(직전 거래 세션 마감), `Instant settledAt(LocalDate exDate)`(분할일 세션 마감), `LocalDate firstTradeDate(LocalDate exDate)`(KST 거래일)
  - `SplitGuard`(`@Component`, package-private):
    - `List<BatchContext> excludeBlocked(List<BatchContext> contexts, LocalDate tradeDate, String batchLabel)`
    - `void refreshPrices(Collection<StrategyTicker> tickers)`: 판정과 보정만 하고 제외하지 않는다. 언제나 지금 세션 기준이라 날짜를 받지 않는다
    - `void restoreOnStartup()`: `ApplicationReadyEvent`에서 최근 10개 세션 안의 분할 종목에 `refreshPrices`를 부른다. 보정은 메모리에만 있어 재시작하면 사라진다. worker role에서만 돈다
    - `Set<UUID> pendingIds(StrategyTicker ticker, Collection<UUID> strategyIds)`: 발효한 분할의 `ensurePending`을 먼저 부른다
    - `Optional<StockSplit> recentSplit(StrategyTicker ticker, LocalDate tradeDate)`: 최근 10개 세션 안, `DISMISSED` 제외

- [ ] **Step 1: `SplitPriceCheckTest` 작성.** RAW 종가는 100, SPLIT 종가는 표의 비율로 만든다.

| 테스트 | 관측(RAW÷SPLIT) | 등록된 분할 | 기대 |
|---|---|---|---|
| 분할 없음 | 모두 1 | 없음 | Normal |
| 분할일 개장 전, 조정됨 | 10개 모두 2 | 이번 세션, 1→2 | Normal |
| 분할일 개장 전, 조정 전 | 모두 1 | 이번 세션, 1→2 | NotAdjustedYet(이번 세션, 2) |
| 사흘 지난 분할 | 앞 7개 2, 뒤 3개 1 | 8번째 세션, 1→2 | Normal |
| 공시 누락, 당일 조정 | 모두 2 | 없음 | Unknown(이번 세션, 2) |
| 공시 누락, 하루 늦은 조정 | 앞 9개 2, 마지막 1 | 없음 | Unknown(10번째 세션, 2) |
| 병합 누락 | 모두 0.5 | 없음 | Unknown(이번 세션, 0.5) |
| 해제한 분할 | 모두 2 | 이번 세션, DISMISSED, 1→2 | Normal |
| 미래 분할은 아직 무관 | 모두 1 | 사흘 뒤, 1→2 | Normal |
| 비율이 다름 | 모두 3 | 이번 세션, 1→2 | Unknown(이번 세션, 3) |
| 비율 미정 | 모두 2 | 이번 세션, null | Normal(PENDING이 이미 막는다) |
| 1% 이내 반올림 | 모두 2.01 | 이번 세션, 1→2 | Normal |
| 값 없음 | 빈 맵 | 무관 | NoData |

- [ ] **Step 2: `SplitTimesTest` 작성.** 분할일이 월요일이면 `effectiveAt`은 금요일 마감이다. 전날이 휴장이면 그 전 거래일 마감이고, 조기 폐장일이면 실제 마감 시각이다.
- [ ] **Step 3: `SplitGuardTest` 작성**
  - `PENDING_전략만_빼고_관리자와_사용자에게_알린다`: 같은 배치의 다른 종목 전략은 남는다
  - `알림_발행이_실패해도_제외한다`
  - `설명되지_않는_비율이면_분할을_만들고_그_배치에서_바로_뺀다`
  - `해제한_분할은_다음_배치에서_다시_막지_않는다`
  - `조정이_늦으면_보정을_걸고_통과시킨다`: 환산을 마친 전략이 남고 `overrideUnadjusted(ticker, exDate, 2)`가 불린다
  - `조정이_끝나면_보정을_해제한다`
  - `재시작하면_최근_분할의_보정을_다시_건다`: 새 `MarketDataClient`와 `SplitGuard`로 `restoreOnStartup()`을 부르면 재시작 전과 `closesBefore`·`dailyCandles` 값이 같다. 시세를 못 읽으면 알리고 기동은 계속한다
  - `시세를_못_읽으면_통과시키고_알린다`, `분할일_당일에_시세를_못_읽으면_뺀다`
  - `분할_전날_마감_배치는_막지_않는다`: `tradeDate < firstTradeDate`이고 발효 전
- [ ] **Step 4: 실패 확인 → 구현 → 통과 확인.** `./gradlew test --tests '*Split*Test'`. 관측 비율을 세션별 기대값(그 세션보다 뒤이고 이번 세션 이하인 분할들의 곱)과 비교한다. 등록 분할만 쓴 기대값과 `DISMISSED`까지 넣은 기대값 중 하나와 맞으면 통과다. 사용자 알림은 `TradingBatchGuard.notifyUser`를 쓴다.
- [ ] **Step 5: 커밋.** `feat(trading): 배치 직전 분할 검사와 차단 판정을 추가한다`

### Task 5: 개장·마감 배치 차단

**Files:**
- Create: `PrivacySplitBasisCheck`
- Modify: `TradingService.java`(`runOpenPlace`, `runClosePlace`), `SplitGuard.java`
- Test: `TradingServiceTest`, `SplitGuardTest`, `PrivacySplitBasisCheckTest`

**Interfaces:**
- Produces:
  - `List<BatchContext> SplitGuard.excludeAbnormalPrices(List<BatchContext> contexts, TradingPriceFetcher.PriceContext prices, LocalDate tradeDate)`
  - `PrivacyTradeBase SplitGuard.screenPrivacyBase(@Nullable PrivacyTradeBase base, LocalDate tradeDate, BigDecimal prevClose)`: 어긋나면 null
  - `static boolean PrivacySplitBasisCheck.matches(PrivacyTradeBase base, @Nullable PrivacyTradeBase beforeSplit, BigDecimal adjustedPrevClose, SplitRatio ratio)`

- [ ] **Step 1: `PrivacySplitBasisCheckTest` 작성.** 비율 1→2, 분할 뒤 전일 종가 50이다.
  - 주문 가격 {48, 52, 90} → true. {96, 104} → false. {60, 180} → true
  - 주문 가격 {48, 52}, 사이클 시작 금액이 같은 직전 표의 평단 100, 이번 표의 평단 98 → false. 평단 49 → true
  - 직전 표가 없거나, 사이클 시작 금액이 다르거나, 한쪽 보유가 0이면 주문 가격만 본다
  - 병합 2→1, 종가 200: 주문 가격 {98, 103} → false
- [ ] **Step 2: `TradingServiceTest`에 추가**
  - `분할_대기_전략은_개장_마감_모두_계획하지_않는다`: `planAll`과 `collectOpenCandidates`에 그 전략이 없다
  - `분할_대기_전략의_저장된_PLANNED_주문도_접수하지_않는다`
  - `전량_제외된_마감_배치는_정지_리포트_규칙대로_마무리한다`: 정지 전략이 있으면 PLACED, 없으면 DONE
  - `분할_검사는_미리포트_제외_다음에_돈다`(`InOrder`)
  - `증권사_현재가가_전일종가의_절반이면_비율_미정_분할을_만들고_뺀다`: 0.54와 1.76은 제외, 0.56과 1.74는 통과. 전일 종가가 현재가로 대체된 종목은 판정하지 않는다
  - `기준에_가까운_비율은_통과시키고_로그를_남긴다`: 0.55~0.65와 1.50~1.75는 종목·비율·거래일을 WARN으로 남긴다. 0.66과 1.49는 남기지 않는다
  - `마감_배치에서_발견하면_남은_개장_주문_수를_알린다`
  - `분할_전_기준표면_PRIVACY만_주문하지_않는다`
- [ ] **Step 3: 실패 확인.** `./gradlew test --tests '*TradingServiceTest' --tests '*PrivacySplitBasisCheckTest'`
- [ ] **Step 4: 구현.** 순서는 `filterScheduledStart` → `excludeUnreportedDays` → `excludeBlocked` → `loadPriceContext` → `excludeAbnormalPrices` → `screenPrivacyBase`(기존) → `SplitGuard.screenPrivacyBase` → 계획이다. 각 단계에서 비면 기존 조기 종료 규칙을 그대로 쓴다. 전일 종가가 현재가로 대체됐는지는 `PriceContext`가 알려야 한다. 표시가 없으면 `TradingPriceFetcher`에 추가한다. 거리 비교는 `|ln(가격 ÷ 기준)|`이다.
- [ ] **Step 5: 통과 확인 후 커밋.** `feat(trading): 분할 반영 전 전략을 개장·마감 배치에서 뺀다`

### Task 6: 마감 리포트, VR 주기 갱신, INFINITE 별지점

**Files:**
- Modify: `TradingService.java`(`reportClose`), `VrCycleRolloverService.java`(평가 종가), `kind/infinite/InfiniteKind.java`(`computeStarPointPrice`, `starPointFromLedger`)
- Test: `TradingServiceTest`, `VrCycleRolloverServiceTest`, `CycleOrderComputerTest`, `CloseReportEquivalenceIT`

**Interfaces:**
- Consumes: `SplitGuard.pendingIds`·`refreshPrices`, `SplitTimes.firstTradeDate`, `StockSplitStore.findAppliedByStrategyId`

- [ ] **Step 1: 실패하는 테스트 작성**
  - `분할_대기_VR은_주문이_없으면_리포트를_건너뛴다`: 원장 행이 생기지 않고 단계는 DONE
  - `분할_대기_전략에_접수_주문이_있으면_리포트를_미루고_PLACED로_남긴다`: 관리자 알림 문구는 "분할 반영 대기"이고 "확정 종가 없음"이 아니다
  - `분할_전날_거래일_리포트는_미루지_않는다`
  - `환산_뒤_재시도하면_분할일_체결이_환산된_원장에_더해진다`: 100주·평단 100을 200주·50으로 환산한 뒤 10주를 52에 매수 → 210주, 평단 50.10
  - `VR_갱신은_평가일_원주가를_그_뒤에_반영한_분할_비율로_나눈다`: 평가일 RAW 100, 1→2 반영, 환산 보유 200주 → 평가금 10,000. 오늘 평가도 같은 식이다
  - `별지점_일봉은_SPLIT으로_조회한다`
  - `별지점_원장_대체는_환산_전_행을_비율로_나눈다`: 환산 전 4행 종가 100, 환산 뒤 1행 50, 비율 2 → 50.00
  - `환산_행이_있어도_리버스_첫날_판정이_바뀌지_않는다`: 상세 [일반, 리버스] 뒤에 상세 없는 환산 행 → 첫날 true
- [ ] **Step 2: 실패 확인.** `./gradlew test --tests '*TradingServiceTest' --tests '*VrCycleRolloverServiceTest' --tests '*CycleOrder*Test'`
- [ ] **Step 3: 구현.** 리포트 대상을 고를 때 `tradeDate >= firstTradeDate`인 `PENDING` 전략을 뺀다. 보류 사유를 구분하도록 `Set<StrategyTicker>` 반환은 유지하고 알림 문구만 사유별로 만든다. `rollIfDue`는 잠금 트랜잭션 안에서 `pendingIds`를 한 번 더 보고 `PENDING`이면 `HELD`를 반환한다. 원장 대체는 `createdAt`이 환산 행(`cyclePositionId`)의 `createdAt`보다 앞인 행만 나눈다. `appliedAt`은 앱 시계라 DB 시각과 비교하지 않는다.
- [ ] **Step 4: 통과 확인.** 단위 테스트와 `./gradlew integration --tests '*CloseReportEquivalenceIT'` → PASS
- [ ] **Step 5: 커밋.** `feat(trading): 분할을 걸치는 리포트·VR 갱신·별지점을 맞춘다`

### Task 7: 원장 편집 차단

**Files:**
- Modify: `StrategyService`(재개), `CapitalLedgerService`(추가·인출), `StrategyUpdateWriter`(시드), `VrReconfigureService`, `ManualTradeCorrectionService`, `StrategyCreationService`(보유 입력 등록), `SplitGuard`
- Test: 각 서비스의 기존 테스트

**Interfaces:**
- Produces(`SplitGuard`, 위반하면 모두 `IllegalStateException`):
  - `void requireNoPending(Strategy strategy)`: "주식분할 반영이 끝나지 않아 처리할 수 없습니다."
  - `void requireLedgerEditable(Strategy strategy)`: 위 조건에 더해 `effectiveAt`~`settledAt` 사이면 "주식분할일 장 마감 뒤에 처리할 수 있습니다."
  - `void requireRegistrable(StrategyTicker ticker)`: 같은 시간 창
  - `void requireSameSplitBasis(Strategy strategy, Collection<LocalDate> tradeDates)`

- [ ] **Step 1: 실패하는 테스트 작성.** 설계 5절 표의 칸을 하나씩 옮긴다.
  - 재개, VR 재설정: `PENDING` 거절, 환산 뒤 허용
  - 투자금 추가·인출, 시드 수정: `PENDING` 거절, 환산 뒤 `settledAt` 1초 전 거절, `settledAt` 허용
  - 보유 10주로 등록: 창 안 거절, 창 밖 허용. 보유 0 등록은 창 안에서도 허용. 다른 종목은 영향 없음
  - 수동 보정, `firstTradeDate`가 D일 때: `PENDING`이면 D-1 허용·D 거절, `APPLIED`면 D-1 거절·D 허용, 분할이 없으면 모두 허용
  - 정지, 보관, 삭제, 주문 취소는 `PENDING`이어도 성공
  - `잠금_뒤에_검사한다`: 투자금 추가에서 `lockForUpdate`가 `requireLedgerEditable`보다 먼저 불린다(`InOrder`)
- [ ] **Step 2: 실패 확인.** `./gradlew test --tests '*CapitalLedgerServiceTest' --tests '*StrategyServiceTest' --tests '*VrReconfigureServiceTest' --tests '*ManualTradeCorrectionServiceTest' --tests '*StrategyCreationServiceTest'`
- [ ] **Step 3: 구현.** 사이클 잠금이 있는 경로는 잠금 다음에 검사해 환산과 직렬화한다. 이 메서드들은 HTTP를 부르지 않는다.
- [ ] **Step 4: 통과 확인 후 커밋.** `feat(trading): 분할 반영 전후의 원장 편집을 제한한다`

### Task 8: 미리보기

**Files:**
- Modify: `NextOrdersPreview.java`(`SkipReason.SPLIT_PENDING("주식분할 반영 대기")`), `TradingPreviewService.java`(`previewBatch`), `NextOrdersResponse.java`(설명), 전략 이력의 `CyclePositionHistoryEntry`와 `CycleHistoryResponse`(trading·stats)에 `boolean splitConversion`, OpenAPI 스냅샷
- Test: `TradingPreviewServiceTest`, `PreOpenShortageWarningServiceTest`

- [ ] **Step 1: 실패하는 테스트 작성**
  - `분할_대기면_SPLIT_PENDING이고_계획을_계산하지_않는다`
  - `종료된_사이클은_분할_대기여도_CYCLE_ENDED다`, `시작전이면_SCHEDULED_START_NOT_REACHED다`
  - `분할_대기_전략은_부족_경고를_만들지_않는다`
  - `이력에서_환산_행만_splitConversion이_true다`: 전략별·계좌별 이력 둘 다. ui가 환산 행을 구분해 보여 주는 데 쓴다
- [ ] **Step 2: 실패 확인.** `./gradlew test --tests '*TradingPreviewServiceTest' --tests '*PreOpenShortageWarningServiceTest'`
- [ ] **Step 3: 구현.** 미리보기는 읽기 전용이라 `ensurePending`을 부르지 않는다. `StockSplitStore.findPendingStrategyIds`를 직접 쓴다.
- [ ] **Step 4: 통과 확인.** 위 테스트와 `./gradlew test --tests '*OpenApiSpecSnapshotTest'` → PASS
- [ ] **Step 5: 커밋.** `feat(trading): 다음 주문 미리보기에 분할 반영 대기를 표시한다`

### Task 9: 수동 반영과 끝수 대금

**Files:**
- Create: `StockSplitService.java`, `T/trading/domain/model/{RegisterSplitCommand,ConfirmSplitCommand,ApplySplitCommand,SplitApplicationView}.java`
- Test: `StockSplitServiceTest`, `StockSplitApplyIT`

**Interfaces:**
- Produces(`@NamedInterface("api") public class StockSplitService`):
  - `List<StockSplitSummary> list()`, `StockSplitSummary summarize(StockSplit split)`, `StockSplit lock(UUID splitId)`(확정·해제 감사용), `StockSplit register(UUID adminId, RegisterSplitCommand command)`, `StockSplit confirm(UUID adminId, UUID splitId, ConfirmSplitCommand command)`, `StockSplit dismiss(UUID adminId, UUID splitId)`
  - `List<SplitApplicationView> applications(UUID splitId)`
  - `SplitApplicationView apply(UUID adminId, UUID splitId, ApplySplitCommand command)`
  - `SplitApplicationView recordCashInLieu(UUID adminId, UUID splitId, UUID strategyId, BigDecimal amount)`
  - 환산 행은 `CyclePositionPort.findSplitConversionIds`로 찾는다(`conversionPositionIds`는 만들지 않았다)
  - `record StockSplitSummary(StockSplit split, @Nullable Instant effectiveAt, int pendingCount, int appliedCount)`: `pendingCount`는 아직 반영하지 않은 대상 전략 수이고 `DISMISSED`면 0이다
  - `record ApplySplitCommand(UUID strategyId, SplitValues expectedBefore, List<LocalDate> expectedClosedTradeDates, BigDecimal holdings, @Nullable BigDecimal avgPrice, @Nullable BigDecimal closingPrice, @Nullable BigDecimal cashInLieu, @Nullable String reason)`
  - `record SplitApplicationView(StockSplit split, SplitApplication application, Strategy strategy, TradingAccount account, SplitValues before, @Nullable SplitConversion computed, @Nullable SplitConversion computedAtApply, @Nullable SplitValues applied, @Nullable BigDecimal brokerQuantity, @Nullable String blockedReason, @Nullable String reasonRequiredMessage, List<LocalDate> closedTradeDates)`. `computedAtApply`는 감사 기록용이다

- [ ] **Step 1: `StockSplitServiceTest` 작성**
  - `계산값대로_반영하면_행_하나와_APPLIED가_생긴다`: 117주·100.01·110.00 → 234주·50.01·55.00. INFINITE여도 상세 저장을 부르지 않는다. `StrategyCapitalChangedEvent`가 한 번 발행된다
  - `계산값과_다르면_사유가_필요하다`
  - `화면이_본_원장과_최신_원장이_다르면_사유가_있어도_거절한다`: `expectedBefore`를 잠금 뒤 다시 읽은 최신 포지션과 `compareTo`로 비교한다(null은 null과만 같다). 문구 "그 사이 원장이 바뀌어 반영하지 않았습니다."
  - `화면이_본_닫을_거래일이_다시_계산한_날짜와_다르면_거절한다`: `expectedClosedTradeDates`는 필수이고 없으면 빈 목록이다. 사유로 풀 수 없다
  - `해제한_분할을_확정하면_DETECTED로_되돌아가고_다음_배치부터_대기가_생긴다`: 가격과 맞지 않게 해제한 분할을 바로잡는 유일한 길이다. 알림 문구도 "날짜와 비율을 바로잡고 환산까지 반영하면 풀립니다"로 고친다
  - `가까운_날짜에_같은_종목_분할이_또_있으면_반영을_거절한다`: 해제하지 않은 다른 분할이 10개 세션 안에 있으면 `blockedReason`("같은 종목의 분할이 가까운 날짜에 하나 더 있습니다. 잘못된 쪽을 해제해야 반영할 수 있습니다."). 가격으로 감지한 날짜와 공시 날짜가 어긋나 두 번 환산하는 것을 막는다
  - `캘린더에_없는_분할일은_등록과_확정을_거절한다`: `effectiveAt`·`settledAt`을 계산할 수 없는 날짜
  - `확정이_실패하는_동안_해제와_반영이_겹치지_않는다`: `apply`·`confirm`·`dismiss`는 먼저 `StockSplitStore.lockForUpdate(splitId)`로 분할 행을 잠그고 다시 읽는다
  - `개장_뒤에_생긴_원장_행이_있으면_계산값을_주지_않고_사유를_요구한다`
  - `보유_0_종가_null이면_행_없이_APPLIED`, `보유_0_종가_있으면_행을_추가한다`
  - `종료된_사이클도_환산한다`
  - 거절(각각 한 테스트): 비율 미정, `effectiveAt` 전, 이미 `APPLIED`, 미종결 주문(PLANNED·SUBMITTING·PLACED), 다른 종목 전략, 보유 음수·소수
  - `분할_전_거래일이_미리포트면_거절하고_사유가_있으면_통과한다`. 오늘이 분할 전 거래일인데 리포트가 남았거나 결과를 모르는 주문이 있을 때도 같다. 통과하면 그 거래일들을 리포트 없이 닫고 `closedTradeDates`로 돌려준다. 분할일 이후 거래일의 미리포트 주문은 거절 사유가 아니다
  - `사유로_통과할_수_있는_조건은_blockedReason이_아니라_reasonRequiredMessage에_담는다`: 분할 전 미리포트와 개장 뒤 원장 행. 둘 다면 문구를 이어 붙인다. 비율 미정처럼 사유로 풀 수 없는 조건은 `blockedReason`이다
  - `반영_뒤_투자금을_고쳐도_before와_applied는_그대로다`: 보유 0이라 행을 만들지 않은 경우도 두 값이 있다
  - `환산한_전략이_있으면_확정과_해제를_거절한다`
  - `해제하면_다음_조회부터_보정이_풀린다`: 보정된 전일 종가 50을 읽은 뒤 `dismiss`하면 바로 다음 `closesBefore`가 100이다. `register`와 `confirm`도 저장 뒤 보정을 새 값으로 다시 건다
  - `끝수_대금은_행을_추가하고_한_번만_받는다`: 예수금 500 → 512.34, 두 번째는 ISE. 보유·평단·종가는 그대로이고 `CycleCapitalEvent`를 만들지 않는다
  - `증권사_조회가_실패해도_목록은_나온다`: `brokerQuantity`가 null. 모의계좌는 조회하지 않고 null이다
- [ ] **Step 2: `StockSplitApplyIT` 작성(`@Tag("integration")`, 커밋 후 정리)**
  - `동시에_두_번_반영해도_원장_행은_하나다`: 스레드 2개, 하나는 성공하고 하나는 ISE. `cycle_position` 증가분 1
  - `환산_뒤_VR_주기_갱신을_해도_PENDING이_다시_생기지_않는다`
  - `반영과_투자금_추가가_겹쳐도_둘_중_하나만_먼저_끝난다`: 최종 보유가 환산 수량과 맞고 예수금이 유실되지 않는다
  - `문서의_되돌리기_절차를_실행하면_환산_전으로_돌아간다`: Task 14의 SQL을 테스트 리소스 `sql/stock-split-undo.sql`에 두고 그대로 실행한다. 최신 포지션이 환산 전 행이고, 적용 기록이 `PENDING`으로 남고, 전략이 다시 차단되고, 다시 `apply`할 수 있다. 끝수 대금 행이 있을 때도 같다
  - `환산_뒤_다른_원장_행이_있으면_되돌리기가_아무것도_바꾸지_않는다`
- [ ] **Step 3: 실패 확인 → 구현.** `register`·`confirm`·`dismiss`는 커밋 뒤 `SplitGuard.refreshPrices`로 보정을 맞춘다. 증권사 보유수량은 `applications`만 조회한다. `apply`는 HTTP를 부르지 않고 `brokerQuantity`를 null로 돌려주며, 쓰기는 `TransactionOperations`로 묶는다. 트랜잭션 안의 순서는 `StockSplitStore.lockForUpdate(분할)` → `lockForUpdate(최신 사이클)` → 적용 기록·최신 포지션 재조회 → 조건 재확인 → 포지션 저장 → `markApplied`다. `markApplied`가 false면 예외로 전부 되돌린다. 미종결 주문은 `SessionTradeDates.tradeDateCandidates`의 날짜와 분할일 이후 날짜에서 찾는다. 단, 분할일 세션이 마감했고 리포트가 보류 중인 접수 주문은 제외한다. 환산해야 그 리포트가 진행된다.
- [ ] **Step 4: 통과 확인.** `./gradlew test --tests '*StockSplitServiceTest'`, `./gradlew integration --tests '*StockSplitApplyIT'` → PASS
- [ ] **Step 5: 커밋.** `feat(trading): 주식분할 수동 반영과 끝수 대금 기록을 추가한다`

### Task 10: 공시 점검 스케줄러와 관찰 로그

**Files:**
- Create: `StockSplitDetector.java`, `StockSplitScheduler.java`
- Test: `StockSplitDetectorTest`, `StockSplitSchedulerTest`

**Interfaces:**
- Produces: `void StockSplitDetector.detect(LocalDate today)`, `void StockSplitService.logBrokerHoldings(StockSplit split)`(점검의 마지막 단계에서 부른다. 접수가 늦어지지 않게 배치에서는 부르지 않는다)

- [ ] **Step 1: 실패하는 테스트 작성**
  - `새_공시를_저장하고_종목_비율_분할일_대상_전략수를_알린다`, `이미_있는_공시는_다시_알리지_않는다`
  - `날짜가_바뀐_공시는_환산_전이면_고치고_PENDING을_다시_만든다`, `환산한_전략이_있으면_고치지_않고_알린다`
  - `가격으로_감지한_분할이_10개_세션_안에_있으면_공시의_날짜와_비율로_고친다`: 행을 새로 만들지 않는다. 환산한 전략이 있으면 고치지 않고 알린다
  - `관리자가_등록한_분할은_덮어쓰지_않는다`, `해제한_분할을_되살리지_않는다`
  - `예정에서_사라지면_알리기만_한다`
  - `공시_조회가_실패하면_알리고_가격_검사는_계속한다`
  - `분할일_전날과_당일_19시30분에_PENDING이_남아_있으면_다시_알린다`
  - `보유수량_로그는_분할일부터_5거래일만_남기고_조회_실패가_점검을_막지_않는다`: 하루 세 번의 점검마다 남긴다. 19:30 값이 개장 전 상태다
  - 스케줄러: cron `0 30 9,14,19 * * *`(KST), 락 `stock-split-check`, 실패는 `TradingErrorReportPort`로 보고
- [ ] **Step 2: 실패 확인.** `./gradlew test --tests '*StockSplit*Test'`
- [ ] **Step 3: 구현.** `PreOpenShortageWarningScheduler`의 형태(`@ConditionalOnWorkerRole`, `SchedulerLockService.tryRun`)를 따른다. 로그 형식은 `[strategyId={}] 분할 보유수량 확인 — 증권사 {}, 원장 {}, 분할일 {}`이고 MOCK 계좌는 건너뛴다.
- [ ] **Step 4: 통과 확인 후 커밋.** `feat(trading): 분할 공시를 하루 세 번 점검한다`

### Task 11: 관리자 API

**Files:**
- Create: `api/ops/adapter/in/web/AdminStockSplitController.java`, `api/ops/application/service/AdminStockSplitService.java`, `api/ops/domain/model/`의 요청 DTO, `api/ops/adapter/in/web/dto/`의 `AdminStockSplitResponse`·`AdminSplitApplicationResponse`
- Modify: `AuditAction.java`(`STOCK_SPLIT_REGISTER`·`STOCK_SPLIT_CONFIRM`·`STOCK_SPLIT_DISMISS` 대상 `"STOCK_SPLIT"`, `STOCK_SPLIT_APPLY`·`STOCK_SPLIT_CASH_IN_LIEU` 대상 `"STRATEGY"`), `MetaEnumRegistry`·`MetaBundle`(새 enum 3개), OpenAPI 스냅샷
- Test: `AdminStockSplitControllerTest`, `AdminStockSplitServiceTest`

**API 계약(ui와 공유, 바꾸면 ui 작업 세션에 알린다).** 수량·가격·금액은 숫자, 날짜는 `YYYY-MM-DD`, 시각은 ISO-8601이다.
- `AdminStockSplitResponse`: `id, ticker, exDate, fromQuantity?, toQuantity?, source(CORPORATE_ACTION|PRICE_CHECK|BROKER_PRICE|ADMIN), status(DETECTED|DISMISSED), effectiveAt?, pendingCount, appliedCount`. `effectiveAt`은 그 날짜의 시장 캘린더가 없으면 null이다. `pendingCount`는 아직 반영하지 않은 대상 전략 수(발효 전이면 앞으로 반영할 수)이고 `DISMISSED`면 0이다. 목록은 분할일 내림차순 `Items`다. 1→2가 2:1 분할이고, 비율 미정이면 두 수량이 null이다
- 등록 `{ticker, exDate, fromQuantity, toQuantity}`, 확정 `{exDate, fromQuantity, toQuantity}`, 해제는 본문 없음. 셋 다 `AdminStockSplitResponse`를 돌려준다
- `AdminSplitApplicationResponse`: `strategyId, accountId, accountNickname, ownerNickname?, broker, strategyType, status(PENDING|APPLIED), before{holdings, avgPrice?, closingPrice?}, computed?{holdings, avgPrice?, closingPrice?, fraction}, applied?{holdings, avgPrice?, closingPrice?}, brokerQuantity?, blockedReason?, reasonRequiredMessage?, closedTradeDates[], cashInLieu?, appliedAt?`. 목록은 `Items`다
  - `PENDING`: `before`는 현재 원장, `applied`는 null. `APPLIED`: `before`는 반영 직전 값, `applied`는 실제 반영한 값으로 고정하고 `computed`·`blockedReason`·`reasonRequiredMessage`는 null
  - `blockedReason`이 있으면 반영할 수 없다. `reasonRequiredMessage`가 있으면 값이 계산값과 같아도 `reason`이 필수다. 계산값과 다르게 보낼 때도 `reason`이 필수다
  - `computed`가 null이고 `blockedReason`도 null이면 관리자가 값을 직접 넣는다. 이때 `reasonRequiredMessage`가 항상 있다
  - `closedTradeDates`는 반영하면 마감 리포트 없이 닫을 분할 전 거래일이다. 반영(POST) 응답에서는 이번에 닫은 날이다. 없으면 빈 배열이고 null이 아니다
  - `brokerQuantity`는 GET에서만 채운다. null이면 `broker`가 `MOCK`일 때는 비교 대상 없음, 그 외는 조회 실패다. POST·PATCH 응답에서는 항상 null이다
- 라벨은 `GET /api/meta`의 `stockSplitSources`·`stockSplitStatuses`·`splitApplicationStatuses`로 준다
- 반영 `{strategyId, expectedBefore{holdings, avgPrice?, closingPrice?}, expectedClosedTradeDates[], holdings, avgPrice?, closingPrice?, cashInLieu?, reason?}`(`expectedBefore`는 필수, 화면이 본 `before`를 그대로 보낸다. 잠금 뒤 최신 원장과 다르면 400. `expectedClosedTradeDates`도 필수, 화면이 본 `closedTradeDates`를 그대로 보낸다. 다시 계산한 날짜와 다르면 400. `reason`은 500자 이내), 끝수 대금 `{amount}`. 둘 다 `AdminSplitApplicationResponse`를 돌려준다
- 거절은 400이고 `detail`이 한국어 문장이다

- [ ] **Step 1: 실패하는 테스트 작성**
  - 설계 "데이터와 API"의 7개 경로가 각각 `StockSplitService`를 부른다. 등록은 201과 `Location`, 나머지는 200이다
  - 비율 0·음수·이전과 이후가 같음, 분할일 없음, 끝수 대금 음수 → 400. 이미 반영 → 400(`ProblemDetailMappings`의 `IllegalStateException` 매핑)
  - 관리자가 아니면 403(`SecurityRouteTableTest` 방식)
  - 반영 감사 로그에 계산값, 입력값, 사유, 이전 수량이 들어 있다
  - `감사_기록이_실패하면_반영도_되돌린다`
- [ ] **Step 2: 실패 확인.** `./gradlew test --tests '*AdminStockSplit*'`
- [ ] **Step 3: 구현.** `AdminTradeController`와 `AdminTradeCorrectionService`를 본뜬다. `apply`는 HTTP를 부르지 않으므로 감사 기록과 한 트랜잭션으로 묶는다. GET은 트랜잭션을 걸지 않는다.
- [ ] **Step 4: 통과 확인.** 위 테스트와 `*OpenApiSpecSnapshotTest`, `com.kista.api.architecture.*` → PASS
- [ ] **Step 5: 커밋.** `feat(ops): 주식분할 관리자 API를 추가한다`

### Task 12: 통계

**Files:**
- Modify: `T/stats/application/service/CapitalLedgerTimeline.java`(`openBasisRealized`에 `Set<UUID> conversionPositionIds` 인자 추가), `StatsSummaryService.java`
- Test: `CapitalLedgerTimelineTest`, `InvestmentIndexCalculatorTest`

- [ ] **Step 1: 실패하는 테스트 작성**
  - `병합_환산은_실현손익을_만들지_않는다`: 개장 평가 1,200(100주, 평단 10, 종가 12), 환산 50주·평단 20 → 0
  - `환산_뒤_절반을_팔면_프리미엄_절반만_실현한다`: 위에서 25주를 28에 매도 → 100
  - `환산_뒤_주식_인출도_이중_계산하지_않는다`
  - `InvestmentIndexCalculatorTest`: `환산한_날의_수익률은_0이다`: 100주·종가 12 → 200주·종가 6
- [ ] **Step 2: 실패 확인 → 구현 → 통과 확인.** `./gradlew test --tests '*CapitalLedgerTimelineTest' --tests '*InvestmentIndexCalculatorTest' --tests '*Stats*Test'`. 환산 행에서는 `prevHoldings`만 새 값으로 바꾼다. ID는 `CyclePositionPort.findSplitConversionIds`로 받는다.
- [ ] **Step 3: 커밋.** `fix(stats): 분할 환산을 매매 손익으로 세지 않는다`

### Task 13: 네 전략 분할 회귀 테스트

**Files:**
- Create(테스트만): `src/test/java/com/kista/tradingcore/stats/domain/backtest/SplitScenario.java`, `SplitScenarioTest.java`

**Interfaces:**
- Consumes: `SplitConversion.of`, `BacktestKind`와 하위 종류(package-private, 같은 패키지), `FillSimulator`, `CycleOrderStrategies`, `PriceCapPolicy`
- Produces: `static Result run(StrategyType type, SplitRatio ratio, Mode mode)`, `record Mode(int blockDays, int convertAt, int times)`, `record Result(List<BigDecimal> ledger, List<BigDecimal> broker, List<PlannedOrder> firstOrders)`

- [ ] **Step 1: `SplitScenario` 작성.** 하루 순서는 `BacktestEngine.runDays`와 같다(체결 → 계획 → 가격 캡 → 예산). 분할일부터 `broker` 수량에만 비율을 곱해(내림) 원장과 따로 센다. 증권사 보유를 넘는 매도는 버린다. `new Random(20261227)`로 120일치 일봉을 만들고 60번째 날에 분할한다. PRIVACY 기준표도 같은 시드로 만든다.
- [ ] **Step 2: 테스트 작성.** 네 전략 × {1→2, 2→1}의 `@ParameterizedTest`
  - `당일_환산이면_끝까지_수량이_같다`: `Mode(0, 0, 1)`
  - `며칠_막았다가_환산해도_수량이_같다`: `Mode(1, 1, 1)`, `Mode(3, 3, 1)`, `Mode(5, 5, 1)`
  - `환산하지_않으면_어긋난다`: `Mode(0, -1, 0)`
  - `막지_않고_3일_늦게_환산하면_어긋난다`: `Mode(0, 3, 1)`
  - `두_번_환산하면_어긋난다`: `Mode(0, 0, 2)`
  - `당일_환산한_첫_주문_금액은_분할이_없을_때와_같다`: 1→2, INFINITE·PRIVACY·DCA. 매수와 매도 각각 합계 금액 차이가 주문 수 × 분할 전 1주 가격 이하다(수량 내림 차이). VR은 사다리 단 수가 달라져 이 비교에서 뺀다
- [ ] **Step 3: 실행.** `./gradlew test --tests '*SplitScenarioTest'` → PASS. 대조군이 통과하지 않는 전략이 있으면 시드를 바꾸지 말고 분할일에 보유와 주문이 있는지부터 확인한다. `git diff --stat src/main`이 이 태스크에서 비어 있어야 한다.
- [ ] **Step 4: 커밋.** `test(stats): 네 전략의 분할·병합 시나리오를 회귀 테스트로 남긴다`

### Task 14: 문서와 전체 검증

**Files:**
- Modify: `docs/agents/modules/tradingcore/trading.md`(차단 표, 환산 규칙), `docs/agents/modules/tradingcore/broker.md`(비율 보정), `docs/agents/modules/api/ops.md`(API 규칙), `docs/agents/docker-infra.md`(반영 절차 런북), `docs/agents/scheduler-time-table.md`, `docs/agents/workflow-batch.md`, `docs/agents/flyway.md`(소유 표), `docs/agents/decisions.md`(자동 되돌리기 없음, 승인 없는 자동 환산 없음), `src/test/resources/architecture/flows.yml`, `README.md`(스케줄러 시각)

- [ ] **Step 1: 문서 갱신.** `docs/agents/docker-infra.md`의 "주식 분할·병합 런북"에 관리자 절차를(`ops.md`에는 API 규칙과 링크만) 순서대로 적는다: 알림 확인 → 비율·날짜 확인 → 분할 전날 리포트 완료 확인 → 증권사 화면과 계산값 비교 → 반영 → 끝수 대금 → FIDA 기준표 확인. 관리자 화면이 없는 동안 그대로 따라 할 수 있게 단계마다 `curl` 예시와 정상 응답, 자주 나오는 거절 문구와 대처를 붙인다. 토큰·ID·수량은 자리표시자로 쓴다.
- [ ] **Step 1-1: 되돌리기 절차 작성.** 같은 런북에 `sql/stock-split-undo.sql`과 같은 내용을 적는다. 한 트랜잭션에서 사이클 행 잠금 → 환산 행(과 끝수 대금 행) 뒤에 다른 원장 행이나 투자금 조정 이벤트가 있으면 중단 → 적용 기록을 `PENDING`으로 바꾸고 `cycle_position_id`·`cash_in_lieu`·반영 전후 값·처리 정보를 비움 → 행 삭제 순서다. **기록을 먼저 고쳐야 한다.** 포지션 FK가 `ON DELETE CASCADE`라 행부터 지우면 적용 기록도 사라진다. 환산 뒤 체결이 이미 반영됐으면 이 절차를 쓰지 않고 새로 판단한다고 적는다. 운영 실행은 사용자 승인이 필요하다.
- [ ] **Step 2: 문서 예산 확인.** `.github/scripts/check-doc-budget.sh` → 통과
- [ ] **Step 3: 전체 테스트.** `./gradlew test integration 2>&1 | grep -E "FAILED|BUILD|ERROR"` → `BUILD SUCCESSFUL`
- [ ] **Step 4: 변이 확인.** 각각 바꿔 테스트가 실패하는지 보고 되돌린다: `SplitConversion`에서 종가 환산 제거, `excludeBlocked`가 원래 목록 반환, `markApplied` 조건 제거, `openBasisRealized`의 환산 분기 제거.
- [ ] **Step 5: 커밋.** `docs(trading): 주식분할 처리 규칙과 관리자 절차를 적는다`
- [ ] **Step 6: 별도 검토자의 전체 브랜치 리뷰.** 계획과 설계 문서는 2단계가 남아 있어 지우지 않는다.

## 문제표와 태스크 대응

| 설계 문제표 | 태스크 |
|---|---|
| 공통: 틀린 원장, 시세 캐시, 현재가 대체 | 3, 4, 5, 9 |
| 공통: 분할 뒤 체결, 개장 뒤 발견 | 5, 6 |
| 공통: 새 사이클·정지·시작 전 전략 | 1, 2, 9 |
| 공통: 등록, 실현손익 | 7, 12 |
| INFINITE: 별지점, 리버스 첫날, 리버스 판정, 병합 지정가 매도 | 5, 6 |
| VR: 사다리, 매일 행, 밀린 갱신, 재환산, 주식 추가 | 1, 6, 7, 9 |
| PRIVACY: 배수 종가, FIDA 기준표 | 1, 5 |
| DCA: 자체 캐시, 지표, 평단·비율, 막힌 회차 | 1, 3, 5 |
| 네 전략 전체 흐름 | 13 |
