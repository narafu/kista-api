# 배치 스케줄러 시간표

이 문서는 각 모듈 `adapter/in/schedule` 패키지의 배치 실행 시점을 정리한다.
스케쥴러 빈은 `kista.role`이 `worker`·`all`(`@ConditionalOnWorkerRole`, env `KISTA_ROLE`)일 때만 등록된다 — 운영에서는 매매·캘린더·KB Land·시세·finance·토큰 정리 전부 `kista-worker` 한 컨테이너에서 실행된다.
`kista-web`은 `KISTA_ROLE=web`이라 어느 스케쥴러도 등록하지 않는다(`deploy/server/docker-compose.yml`).
모든 시각은 `KST` 기준이다.
락 TTL은 성공했을 때만 유지된다(매매 접수·리포트는 성공해도 바로 푼다). `SchedulerJobRunner.run(name, Runnable)`처럼 예외를 삼키고 성공 여부를 돌려주는 작업은 `SchedulerLockService.tryRunJob`(수집·정리 스케쥴러는 이를 묶은 `LockedJobRunner`)으로 감싸 실패면 락을 바로 푼다(`tryRun`이면 실패도 성공으로 보고 TTL 동안 수동 재실행이 막힌다). 수동 실행이 락에 막히면 관리자에게 건너뜀 알림이 간다.
거래 관련 시각을 바꾸면 `deploy/server/trading-windows`(kista-infra 배포 가드가 읽는 매매 보호 창)도 함께 고친다 — `TradingWindowsFileTest`가 개장·마감 배치 시각(DST·비DST·조기 마감)을 창이 덮는지 대조한다.

## 거래 관련

| 작업 | 실행 시점 | 락 TTL | 용도 |
|---|---:|---:|---|
| 장 개시 스케쥴러 | 실제 개장 시각 1회 예약 (정규장 DST 22:30·비DST 23:30 KST) | 30m | 개장용 주문 생성 및 선접수. cron이 아니라 `TaskScheduler` 1회 예약(06 T3, 판정표 `TradingBatchStep` OPEN_PLACE) — 매시 :05 `TradingBatchScheduler#reconcile`과 기동 시 `recover`가 오늘·내일 거래일분을 등록. 개장 시각은 `trading_ref.us_market_sessions.open_at`. 대상 전략·시세·기준표는 개장 시각에 확정 |
| 마감 매매 스케쥴러 | 실제 마감 30분 전 1회 예약 (정규장 DST 04:30·비DST 05:30, 조기 마감일 DST 01:30·비DST 02:30 등) | 30m | 마감용 주문 생성 및 실행. cron이 아니라 `TaskScheduler` 1회 예약 — 개장 예약 발화 때 그 거래일분을 등록하고, 매시 `reconcile`과 기동 시 `recover`가 재등록. 마감 시각은 `trading_ref.us_market_sessions`(Alpaca `close`). 마감 리포트는 접수와 따로 마감 20분 뒤(05:20/06:20 KST, 조기 마감일 closeAt+20)에 예약돼 돌고(`TradingBatchStep` CLOSE_REPORT) 확정 종가가 없으면 10분 뒤 1회 재시도, 그래도 없거나 전략별 실패가 남으면 `reconcile`이 매시 :05에 closeAt+40분부터 재시도한다. 지난 거래일 미리포트가 있으면 시각과 무관하게 매시 오래된 날부터 다시 리포트한다(`workflow-ledger-price.md` "시세 출처") |
| 매매 예약 보정 (`TradingBatchScheduler#reconcile`) | 매시 05분 KST | — | 오늘·내일 개장·마감 접수·리포트 예약 누락 재등록(접수는 예약만, 실행하지 않음), 캘린더 갱신으로 시각이 바뀐 예약 취소 후 재등록 (지난 예약 시각은 조용히 건너뜀). 끝나지 않은 오늘 리포트와 지난 거래일 미리포트 재시도 예약 |
| 매매 하트비트 (`TradingBatchScheduler#pingDailyHeartbeat`) | 매일 07:35 KST | — | healthchecks.io 체크(cron `30 7 * * *`, KST, grace 30분)용 하루 1회 핑. 오늘 거래일의 개장·마감 배치가 모두 `DONE`이거나 휴장(세션 없음)이면 보낸다. 끝나지 않았거나 세션 조회가 실패하면 생략한다. 접수 미완료여도 리포트가 끝났으면 보낸다(관리자 알림이 따로 간다). 슬롯(07:30)보다 먼저 온 핑은 그날 몫으로 세지 않아 5분 뒤에 보낸다. 07:35에 kista-worker가 내려가 있으면 핑이 빠지므로 배포는 07:30~07:40을 피한다 |
| 미접수 주문 정리 (`UnsubmittedOrderCleanupScheduler`) | 매일 09:30 KST | 30m | 거래일이 오늘보다 이전인 PLANNED 주문을 FAILED로 확정 — 놓친 날은 다음 실행이 함께 정리 |
| API 키 만료 점검 | 매일 10:00 KST | 30m | 만료 30·7·0일 전 알림 이벤트 발행(거른 날의 단계는 다음 실행이 보냄) |
| 주식분할 공시 점검 (`StockSplitScheduler`) | 매일 09:30·14:30·19:30 KST | 30m | 전략 종목 전체의 분할 공시(Alpaca corporate-actions, 분할일 10일 전~60일 뒤)를 등록·갱신하고 관리자에게 알린다. 관리자가 정한 분할·해제한 분할·이미 반영한 분할은 고치지 않고, 공시와 다르면 09:30에 알린다(분할일이 나흘 전~이틀 뒤면 매번). 분할일부터 5번째 거래일까지 증권사와 원장의 보유수량을 매번 로그로 남긴다. 09:30은 공시에서 사라진 분할도 알리고, 19:30은 전 종목의 시세를 비교하고 분할일 전날·당일에 반영하지 않은 전략과 비율 미정을 다시 알린다 |
| 개장 전 부족 경고 (`PreOpenShortageWarningScheduler`) | 월~금 20:00 KST | 30m | 개장 배치와 같은 거래일(내일 KST)을 미리보기와 같은 판정(`TradingPreviewService.previewBatch`)으로 계산해 원장 예수금·계좌 예수금·판매 가능 수량 부족을 계좌별 1건 사용자 알림(`PreOpenShortageWarningEvent`). 조회 전용 — 주문·원장 변경 없음, 증권사 조회 실패는 경고만 생략. 다음 거래일 세션이 없으면(휴장) 건너뜀 |

## 시세 및 지수

| 작업 | 실행 시점 | 락 TTL | 용도 |
|---|---:|---:|---|
| 공포탐욕지수 수집 스케쥴러 | 매일 07:00·12:00·18:00 KST | 30m | CNN Fear & Greed 지수 수집/저장 — 07:00 미국 장 마감 확정값, 12:00·18:00은 앞 수집 실패 대비 재수집(CNN 값이 그대로면 저장 생략). 실행마다 30초·2분 간격 재시도 (크립토는 수집 없이 조회 시 alternative.me 직접 호출) |
| 벤치마크 ETF 지수 종가 동기화 스케쥴러 | 매일 09:00 KST | 30m | ETF/지수 종가 저장 |

## 캘린더

| 작업 | 실행 시점 | 락 TTL | 용도 |
|---|---:|---:|---|
| 기동 시 캘린더 초기 적재 | 앱 기동 직후 | 1h | 당해 연도 포함 3년치 + 기존 휴장일 보유 연도 중 휴장일·세션(`us_market_sessions`, 연 전체 일자)이 빠진 연도 적재 |
| 연간 캘린더 갱신 스케쥴러 | 매년 1월 1일 00:00 KST | 1h | 당해 연도 포함 3년치 갱신 |
| 일간 캘린더 갱신 스케쥴러 | 매일 12:00 KST | 30m | 이번 달·다음 달 데이터 최신화 — 월중에 공지된 임시 휴장·조기 마감 반영(개장·마감 예약은 매시 :05 보정이 바뀐 시각으로 다시 건다). 오늘 이후 날짜가 바뀌면 관리자에게 알린다 |

## 보존 기한 정리

| 작업 | 실행 시점 | 락 TTL | 용도 |
|---|---:|---:|---|
| 만료 RT 정리 스케쥴러 | 매일 04:00 KST | 30m | 만료 refresh token 삭제 |
| 오류 로그 정리 (`AppErrorLogCleanupScheduler`) | 매일 04:10 KST | 30m | 처리 30일·생성 90일이 지난 `app_error_logs` 삭제 |
| 가계부 초대 정리 (`FinanceInvitationCleanupScheduler`) | 매일 04:10 KST | 30m | 만료 또는 수락·거절 30일이 지난 초대 삭제 |
| 가계부 삭제 계좌 정리 (`FinanceDeletedAccountCleanupScheduler`) | 매일 04:10 KST | 30m | 지운 지 30일이 지난 가계부 계좌의 계좌번호 비우기 |
| 탈퇴 사용자 개인정보 정리 (`WithdrawnUserPurgeScheduler`) | 매일 04:20 KST | 30m | 탈퇴 30일이 지난 사용자의 개인정보 비식별화와 가계부 하드 삭제. 매매 원장은 보존 |
| 동의 전 가입 정리 (`SignupCleanupScheduler`) | 매시 40분 | 30m | 약관에 동의하지 않고 24시간이 지난 신규 가입 정보 하드 삭제(관리자 제외). 완료는 알리지 않고 실패만 알린다 |
| 매매 배치 기록 정리 (`TradingBatchRunCleanupScheduler`) | 매일 04:10 KST | 30m | 거래일이 180일 지난 `trading_batch_run`·`trading_batch_report` 삭제. 미리포트 거래일이 남아 있으면 리포트 마커는 지우지 않는다. 완료는 알리지 않고 실패만 알린다 |

## 외부 데이터

| 작업 | 실행 시점 | 락 TTL | 용도 |
|---|---:|---:|---|
| KB Land 주택 벤치마크 수집 스케쥴러 | 매주 토요일 08:00 KST | 30m | 주택 벤치마크(월간 5분위 가격) 수집/저장 |
| KB Land 주간 아파트 매매가격지수 수집 스케쥴러 | 매주 토요일 08:10 KST | 30m | 주택 벤치마크(주간 매매가격지수, 20년 전체) 수집/저장 |

## 알림

| 작업 | 실행 시점 | 락 TTL | 용도 |
|---|---:|---:|---|
| 가계부 등록 리마인더 (`FinanceRegistrationReminderScheduler`) | 매월 말일 21:00 KST | 30m | 가계부 기록(내 개인·현재 그룹)이 있는 ACTIVE 사용자 중 이번 달 장부(내 개인·현재 그룹·그룹원 개인) 기록이 없는 사람에게 알림 — 가계부를 쓴 적 없는 사용자는 제외 |

## 참고

- 모든 스케줄러는 `kista.role`이 worker·all일 때만 동작한다 — 운영에서는 `kista-worker` 컨테이너만 worker다.
- 매매 배치(개장·마감 접수·리포트)는 cron이 아니라 실제 개장·마감 시각의 예약으로 돌고, 단계 안에서 기다리지 않는다.
- 실제 운영 흐름은 [docs/agents/workflow.md](workflow.md)도 함께 보면 된다.

## 거래일 경계: 실제 마감 30분 전 (2026-11-11 변경)

거래일 경계는 "그날 거래일 주문을 마감 배치가 넘겨받는 시각"이다. 조기 마감일(13:00 ET 마감, KST 02:00/03:00)을 맞추려고 고정 04:30에서 **그 거래일 실제 마감 30분 전**으로 바꿨다(`calendar`의 `SessionTradeDates.nextTradeDate` — 미리보기·VR 재설정·DCA 다음 실행일 공용, 계산 본체는 `MarketSessionTimes.nextTradeDate`라 시장 세션 API `tradeDateKst`도 같은 경계). 휴장일은 04:30 KST 경계로 폴백한다(`MarketSessionTimes`).

- 예외: 개장 배치 판정(`TradingBatchStep` OPEN_PLACE — 예약·재개·수동 공용)은 04:30 경계를 유지한다 — min(실제 마감 30분 전, 거래일 04:30 KST)을 넘기면 실행하지 않는다. 수동 실행(`TradingBatchScheduler.runOpenNow`)은 오늘·내일 거래일 중 지금 개장 창(개장 ~ 그 경계) 안인 날만 돌고, 둘 다 아니면 응답으로 거절한다(→ `workflow-batch.md`)(체크포인트는 보지 않아 DONE 뒤에도 다시 돈다).않고, 수동 실행도 개장 ~ 그 시각 밖이면 거부한다.
- 기존 결정의 손해(마감 30분 전~마감 동안 다음 거래일 계획 표시)는 그대로다.
- 취소·인출 약정·보관 점검의 대상 날짜는 경계를 계산하지 않고 `SessionTradeDates.tradeDateCandidates`가 오늘·내일(KST)을 항상 함께 본다(다음 거래일은 둘 중 하나라 빠지는 주문이 없다). 그래서 캘린더가 미적재여도 전략 정지·삭제·탈퇴·인출은 막히지 않는다 — fail-closed는 주문 생성·마감 예약 경로(`nextTradeDate`)에만 남긴다.
