# 지침서 06 부속. T4(스케줄러 통합)·T5(시각 모델)·T7(뒷정리) 설계

2026-12-23 작성. 구현은 R7(1-9) 뒤에 시작한다. 본문과 [06 지침서](06-batch-orchestration.md)가 다르면 이 문서가 우선한다.

**근거로 읽은 코드**: 운영 main(83f6aa17e) 위에 배포 일정 #1-3 ~ #13을 순서대로 로컬에서만 합친 상태. 스케줄러 3개와 판정표는 일정 문서의 충돌 규칙대로 합쳤다. 매매와 무관한 일부 파일은 `duet/integ/merge-order-2026-12-23`의 것을 가져와 **통합본 전체는 컴파일되지 않았고 테스트도 돌리지 않았다**. 스케줄러의 모양을 읽는 용도로만 썼다. #14(R7) 이후는 합치지 않았다. 착수할 때 1절과 2절을 그때의 main과 다시 대조한다.

## 0. 지침서·지시문의 전제 중 틀린 것

| # | 전제 | 실제 | 설계에 미치는 영향 |
|---|---|---|---|
| 1 | D3: 수동 실행 차단 구간을 `DstInfo.sessionAt`에서 세션 기반으로 옮긴다 | 차단 대상이던 "바로 주문"이 2026-11-21에 삭제돼 `sessionAt`·`isRegularSessionActiveAt`·`lastSessionOpenInstantAt`·`calculate`·`nextTradeDate`·`nextTradeDateAt`·`marketCloseAt`의 main 호출처가 0건이다(`DstInfo` 내부 호출 제외) | 옮길 것이 없다. **D3은 폐기**하고 삭제만 한다. 수동 배치 실행의 차단은 판정표의 창이 이미 한다 |
| 2 | 매시 보정(`reconcile`)도 Run이면 실행한다(06 2-3) | 지금 매시 보정은 개장·마감 접수를 **예약만** 한다. 실행하면 실패한 개장이 다음 05분에 자동 재실행되고, 실행 중인 배치(PLACING)를 중단으로 오인해 가짜 이중 접수 경고를 낸다 | T4는 지금 동작을 지킨다. 매시 보정은 접수 단계의 Run을 실행하지 않는다. 자동 재시도는 8절의 결정 항목이다 |
| 3 | T7에서 `STARTED`를 지운다 | 세 곳이 기댄다: 수동 재실행이 이전 `DONE`을 덮는 표식, 접수 없이 리포트만 한 날의 행 생성(`TradingService#reportClose`), "행이 없으면 배치가 돌지 않은 날"이라는 판정(`TradingCloseScheduler#alertUnreportedPastDay`) | **`STARTED`는 남기고 `PLANNED`만 없앤다** |
| 4 | `CLOSE_REPORT`는 PLACED일 때만 Run, `closeAt + 10분` | #13부터 DONE이 아니면 Run이고, 시각은 `closeAt + 20분`이다 | 1절 표를 따른다 |
| 5 | T7에서 `BatchInterruptedEvent`를 지운다 | #7-1이 지운다 | T7에서 할 일이 아니다. 착수할 때 없는지만 본다 |
| 6 | ui 10 T13의 접수 문구 "결과는 관리자 텔레그램으로 갑니다" | 매매 잡의 완료 알림은 가지 않는다. 실패 알림은 `fix/trading-batch-failure-alert`가 배포된 뒤부터 간다 | 문구를 고친다([ui 전달 지시문](06-t4-ui-handoff.md)) |

## 1. 통합 뒤 `TradingBatchScheduler`의 판정표

판정은 지금의 `TradingBatchStep.decide(세션, phase, 지금, 트리거)`를 그대로 쓴다. 새 규칙은 없다. 모든 시각은 캘린더 세션의 `openAt`·`closeAt`에서 나온다.

| 행 | 단계 | 조건 | 판정 |
|---|---|---|---|
| X0 | 전부 | 세션 없음(휴장) | Skip |
| O1 | `OPEN_PLACE` | phase = DONE (수동은 phase를 보지 않음) | Skip |
| O2 | | `openAt` 전 | Reserve(`openAt`) |
| O3 | | `openAt` ≤ 지금 < min(`closeAt` − 30분, 거래일 04:30 KST) | Run (PLACING이면 이중 접수 경고) |
| O4 | | 창 이후 | Missed "[개장 재개 누락]" |
| C1 | `CLOSE_PLACE` 자동 | phase = PLACED·DONE | Skip |
| C2 | | `closeAt` − 31분 전 | Reserve(`closeAt` − 30분) |
| C3 | | `closeAt` − 31분 ≤ 지금 < `closeAt` − 10분 | Run (PLACING이면 이중 접수 경고) |
| C4 | | 창 이후 | Missed "[재개 불가]" |
| M1 | `CLOSE_PLACE` 수동 | `closeAt` − 90분 ≤ 지금 < `closeAt` − 10분 | Run |
| M2 | | 창 밖 | Missed "[마감 접수 불가]" |
| M3 | | 창 안이고 phase = PLACED (지금은 스케줄러가 판정) | Missed "[마감 접수 불가] 접수 완료 후 리포트 대기 중" — 표로 옮긴다 |
| R1 | `CLOSE_REPORT` | phase = DONE | Skip |
| R2 | | `closeAt` + 20분 전 | Reserve(`closeAt` + 20분) |
| R3 | | 거래일의 다음 KST 자정 전 | Run (PLACED가 아니면 접수 미완료 경고) |
| R4 | | 거래일 경과 | Missed "[마감 리포트 누락]" |

같은 판정이라도 부르는 쪽에 따라 하는 일이 다르다. 지금 동작을 그대로 옮긴 표다.

| 판정 | 기동 재개(오늘·내일) | 매시 05분 보정(오늘·내일) | 예약 발화 | 관리자 수동 |
|---|---|---|---|---|
| Reserve | 예약 | 예약(시각이 바뀌었으면 취소 후 재등록, 이미 발화한 예약은 건드리지 않음) | 다시 예약(최소 1초 뒤) | 개장: "[개장 접수 불가]" 알림 |
| Run: 개장·마감 접수 | "[재개]" 알림 → 락 인수 → 실행 | **실행하지 않는다** | 락 획득 → 실행 | 락 획득 → 실행 |
| Run: 리포트 | "[재개]" 알림 → 락 인수 → 실행 | `closeAt` + 40분 뒤이고 DONE이 아니면 재시도 예약. 지난 거래일 미리포트(`findUnreportedBefore`)도 같은 재시도에 포함 | 락 획득 → 실행. 보류 종목이 있으면 10분 뒤 한 번 더 | 없음 |
| Skip | 없음 | 없음 | 로그 | 휴장 알림 |
| Missed: 개장 | 없음(8절 결정 3) | 없음 | 알림 | 알림 |
| Missed: 마감 접수 | 알림 후 리포트 단계로 넘어감 | 없음 | 알림 | 알림 |
| Missed: 리포트 | 없음(매시 재시도가 이어받음) | "[마감 리포트 미반영]" 프로세스당 1회 | 알림 | 없음 |

구현할 때 지킬 것:

- 판정은 두 번 한다. 부르는 쪽에서 한 번, `TradingBatchSerialExecutor`와 락 안에서 실행 직전에 한 번 더 한다.
- 개장 예약이 발화하면 먼저 그 거래일의 마감 예약을 맞춘다(지금 `closeScheduler.schedule`).
- 기동 재개의 순서는 내일 마감 → 오늘 마감 → 오늘 개장 → 내일 개장이고, 단계마다 실패를 격리한다. 요일 분기(화~토)는 세션 유무로 대신한다.
- `@Profile("!local")`은 기동 재개에만, `@Order(LOWEST_PRECEDENCE)`(캘린더 적재 뒤)도 기동 재개에만 건다. 매시 보정과 예약은 local에서도 돈다.
- 중복 상수(`ORDER_MARGIN`·`PLACEMENT_MARGIN`·`EARLY_FIRE_TOLERANCE`·`MANUAL_WINDOW`)는 판정표에만 남긴다.
- 잡 이름은 바꾸지 않는다. `SchedulerNotifierTradingJobsTest`가 소스와 대조한다.

**달라지는 동작 1건**: 기동이 `closeAt` − 31분 ~ −30분 사이에 끝나면 지금 재개기는 −30분에 예약하고, 표는 바로 실행한다. 최대 1분 이르다. 배포 전 확인표에 적는다.

### 수동 실행 창 (KST)

| | DST | 비DST | 조기 마감(예: 02:00 마감) |
|---|---|---|---|
| 개장 | 22:30 ~ 04:30 | 23:30 ~ 04:30 | 22:30 ~ 01:30 |
| 마감 | 03:30 ~ 04:50 | 04:30 ~ 05:50 | 00:30 ~ 01:50 |

## 2. 스케줄러 테스트 → 표의 행 대응

"골격"은 표로 대신할 수 없는 예약·락·알림·핑 동작이다. `TradingBatchSchedulerTest`로 옮겨 남긴다. "표"는 `TradingBatchStepTest`에 이미 행이 있어 지운다. #13 위에 새로 생긴 `runNow_락을_얻지_못하면_관리자에게_알린다`(개장·마감 각 1개)도 골격이다.

### TradingOpenSchedulerTest

| 테스트 | 행 | 처리 |
|---|---|---|
| register_beforeOpen_reservesAtOpenAtWithoutRunning | O2 | 골격(예약 등록) |
| register_sameOpenAtTwice_reservesOnce | O2 | 골격(중복 예약) |
| register_openAtChanged_cancelsAndReservesAgain | O2 | 골격(시각 변경). 마감의 같은 테스트와 단계 인자로 합친다 |
| register_holiday_doesNotReserve | X0 | 표 |
| register_doneBatch_doesNotReserve | O1 | 표 |
| register_sessionLookupFails_reportsAndReturnsNull | — | 골격(기동 경로 조회 실패 알림) |
| reconcile_sessionLookupFails_logsOnlyWithoutAlert | — | 골격(매시 경로는 로그만) |
| reconcile_registersTodayAndTomorrow | O2 | 골격 |
| callback_atOpen_schedulesCloseAndPlacesOpenWithTradeDate | O3 | 골격 |
| callback_noActiveStrategies_placesOpenWithEmptyList | O3 | 골격 |
| callback_firedSlightlyEarly_reservesAgainWithoutRunning | O2 | 골격(재예약 최소 1초) |
| callback_pastWindow_alertsMissedWithoutRunning | O4 | 골격(알림) |
| callback_doneBeforeFire_skips | O1 | 표 |
| callback_lockNotAcquired_notDone_alertsMissedButSchedulesClose | O3 | 골격(락) |
| callback_lockNotAcquired_doneMeanwhile_noAlert | O1 | 골격(락) |
| callback_placeOpenFails_publishesFailedLifecycleEventWithoutHeartbeat | O3 | 골격 |
| callback_interrupted_restoresInterruptFlagAndReports | O3 | 골격 |
| runNow_insideOpenWindow_placesForThatTradeDate | O3 | 골격(거래일 고르기) |
| runNow_outsideOpenWindow_alertsWithoutPlacing | O2·O4 | 골격(알림) |
| runNow_afterTradeDateCutoffWhileSessionStillOpen_doesNotPlaceNextDay | O4 | 표 |
| runNow_afterMidnight_placesForToday | O3 | 골격(거래일 고르기) |
| runNow_earlyCloseDay_windowEndsThirtyMinutesBeforeActualClose | O4 | 표 |
| runNow_sessionLookupFails_alertsWithoutTakingLock | — | 골격 |
| runNow_창_밖이나_휴장이면_접수하지_않고_관리자에게_알린다 | X0·O2 | `runNow_outsideOpenWindow…`와 같은 검증이라 합친다 |
| resume_takesOverOpenLock_runsOpenBatch | O3 | 골격(락 인수) |
| resume_windowPassedWhileWaitingForLock_alertsAndDoesNotPlace | O4 | 골격(실행 직전 재판정) |
| runNow_실패하면_락에_실패를_전달한다 | O3 | 골격(락 해제) |
| resume_실패하면_락에_실패를_전달한다 | O3 | 골격(락 해제) |
| heartbeatSlot_holidayWithoutSession_pingsOpen | X0 | T7까지 유지, T7에서 하루 1회 핑 테스트로 교체 |
| heartbeatSlot_tradingDayBatchStillPending_doesNotPing | — | 위와 같음 |
| heartbeatSlot_tradingDayBatchDoneEarly_pingsOpen | O1 | 위와 같음 |
| heartbeatSlot_calendarNotLoaded_doesNotPingOrThrow | — | 위와 같음 |
| heartbeatSlotCron_firesAfterHealthchecksOpenSlot | — | T7에서 삭제 |

### TradingCloseSchedulerTest

| 테스트 | 행 | 처리 |
|---|---|---|
| run_callsExecuteBatchWithAllContexts | C3 | 골격 |
| run_addsPausedStrategiesWithOrders_activeWinsOnDuplicate | C3 | 골격(대상 전략 고르기) |
| run_noActiveStrategies_callsExecuteBatchWithEmptyList | C3 | 골격 |
| run_interruptedException_restoresInterruptFlag | C3 | 골격 |
| run_executeBatchException_publishesFailedLifecycleEvent | C3 | 골격 |
| runNow_insidePlacementWindow_runsImmediateBatch | M1 | 골격 |
| runNow_afterPlacementCutoff_rejectsWithAdminAlert | M2 | 골격(알림) |
| runNow_windowBoundaries_dstAndNonDst | M1·M2 | 표 |
| runNow_eveningBeforeCron_rejects | M2 | 표 |
| run_lockNotAcquired_skipsSchedulerBody | C3 | 골격(락) |
| resume_takesOverCloseLock_runsFullBatch | C3 | 골격(락 인수) |
| resumeReport_beforeReportTime_onlyReserves | R2 | 골격 |
| resumeReport_afterReportTime_takesOverAndReportsWithoutCloseNotice | R3 | 골격 |
| schedule_registersReportReservationAtClosePlus20Minutes | R2 | 골격 |
| reconcile_registersReportReservationForToday | R2 | 골격 |
| reportCallback_placed_reportsWithCloseNoticeAndPings | R3 | 골격 |
| reportCallback_firedEarly_rebooksSameFireAtWithoutReporting | R2 | 골격 |
| reportCallback_lockNotAcquired_skipsWithoutAlert | R3 | 골격(락) |
| runNow_phasePlaced_alertsWithoutPlacing | M3 | 표에 행을 추가한 뒤 삭제 |
| reportCallback_deferredTickers_schedulesRetryTenMinutesLater | R3 | 골격 |
| reportRetryCallback_reportsWithoutCloseNoticeButAlertsDeferred | R3 | 골격 |
| autoPlaceCallback_phasePlaced_runsNeitherPlaceNorReport | C1 | 표 |
| afterPlace_phaseDone_pings | C1 | T7에서 삭제 |
| afterPlace_phasePlaced_doesNotPingAndRegistersReport | R2 | 골격. 핑 단언은 T7에서 삭제 |
| schedule_usesActualEarlyCloseAndSuppressesDuplicates | C2 | 시각은 표, 중복 예약은 개장과 합친 골격 |
| reconcile_changedCloseReschedulesAndPastTodayIsSilent | C2·C4 | 골격 |
| 접수가_끝나지_않은_날의_리포트는_관리자에게_알리고_핑을_보내지_않는다 | R3 | 골격. 핑 단언은 T7에서 삭제(3절) |
| reconcile_deferredReportAfterRetryWindow_runsReportResume | R3 | 골격 |
| reconcile_unreportedPastDays_reportsOldestFirstForThoseStrategiesOnly | R4 | 골격 |
| reconcile_deferredReportPending_doesNotScheduleTwice | R3 | 골격 |
| reconcile_placedBeforeRetryWindow_schedulesNothing | R3 | 골격 |
| reconcile_reportDone_schedulesNothing | R1 | 표 |
| reconcile_deferredReportLockHeld_skipsSilentlyWithoutTakeOver | R3 | 골격(락) |
| callback_firesSlightlyEarly_stillRuns | C3 | 표 |
| schedule_holidayAndDoneDoNotRegister | X0·C1 | 표 |
| schedule_missingDataAndRejectedRegistrationAlert | — | 골격 |
| callback_afterCutoffAlertsWithoutExecuting | C4 | 골격(알림) |
| 수동_접수가_끝나_락이_남은_날은_자동_예약이_누락_알림을_보내지_않는다 | C1 | 골격(락) |
| 접수가_끝나지_않았는데_락을_못_얻으면_누락을_알린다 | C3 | 골격(락) |
| callback_doneAfterReservationDoesNotRun | C1 | 표 |
| callback_exceptionIsReportedToAdmin | C3 | 골격 |
| heartbeatSlotCron_firesAfterHealthchecksCloseSlot | — | T7에서 삭제 |
| heartbeatSlot_holidayWithoutSession_pings | X0 | T7에서 하루 1회 핑 테스트로 교체 |
| heartbeatSlot_earlyCloseBatchAlreadyDone_pings | R1 | 위와 같음 |
| heartbeatSlot_regularDayBatchStillPending_doesNotPing | — | 위와 같음 |
| heartbeatSlot_calendarNotLoaded_doesNotPingOrThrow | — | 위와 같음 |
| runNow_실패하면_락에_실패를_전달해_뒤이은_자동_접수를_막지_않는다 | M1 | 골격(락 해제) |
| resume_실패하면_락에_실패를_전달한다 | C3 | 골격(락 해제). 개장과 합친다 |
| run_실패해도_락_획득_실패로_잘못_알리지_않는다 | C3 | 골격(락) |
| runNow_접수_도중_끊긴_날이면_이중_접수_확인을_알리고_실행한다 | M1 | 골격(알림) |
| reconcile_placementUnfinished_schedulesRetry | R3 | 골격 |
| reconcile_closeNeverRan_schedulesRetry | R3 | 골격 |
| reconcile_holidayWithoutUnreportedDays_schedulesNothing | X0 | 골격 |
| reconcile_afterMidnightWithReportDone_doesNotAlert | R1 | 골격 |
| reconcile_afterMidnightWithUnfinishedReport_alertsOnce | R4 | 골격 |

### TradingBatchResumerTest

| 테스트 | 행 | 처리 |
|---|---|---|
| close_noRow_beforeCutoff_resumesFullBatch | C3 | 골격(기동 재개 알림) |
| close_planned_afterCutoff_alertsAndReportsOnly | C4 | 골격(접수 불가 뒤 리포트로 넘어감) |
| close_placing_beforeCutoff_warnsThenResumes | C3 | 골격(경고) |
| close_placed_anyTimeInWindow_resumesReport | R3 | 골격 |
| close_placed_reportReservable_reservesWithoutAlertOrResume | R2 | 골격 |
| close_done_nothing | C1·R1 | 표 |
| monday_morning_reservesOnlyWithoutResuming | X0 | 표(요일 분기가 없어진다) |
| open_registersTodayAndTomorrow | O2 | 매시 보정의 같은 테스트와 합친다 |
| open_run_alertsAndResumesWithTradeDate | O3 | 골격 |
| open_runAfterMidnight_tradeDateIsToday | O3 | 표 |
| open_runInterruptedWhilePlacing_warnsThenResumes | O3 | 골격(경고). 마감과 합친다 |
| open_reserveSkipOrMissed_noAlertNoResume | O1·O2·O4 | 골격. 결정 3이 승인되면 기대값이 바뀐다 |
| close_resumeThrows_reportedToAdmin | — | 골격(단계별 격리) |
| close_started_beforeCutoff_resumesFullBatch | C3 | 표 |
| beforeOrderTime_reservesCloseAndResumesOpen | C2·O3 | 골격(순서) |
| earlyClose_afterOrderTimePrioritizesCloseAndSkipsOpen | C3·O4 | 골격(순서) |
| holiday_skipsReservationAndRecovery | X0 | 표 |
| missingSession_reportsErrorAndContinuesOtherSteps | — | 골격(단계별 격리) |

테스트 클래스 이름을 바꾸거나 지울 때 함께 고칠 곳: `flows.yml`의 `code:`, `ArchitectureMapTest`, `SchedulerDisabledContextTest`, `MockTradingBatchResumer`, `SchedulerNotifierTradingJobsTest`, `AdminSchedulerControllerTest`, `TradingWindowsFileTest`, `docker-infra.md`, `workflow-batch.md`, `scheduler-time-table.md`, `decisions.md`, `modules/api/ops.md`, `deploy/server/README.md`.

## 3. 재기동 때 사라지는 메모리 상태

| 상태 | 위치 | 재기동 뒤 | 잊으면 | T4·T7 처리 |
|---|---|---|---|---|
| 개장 예약 | `TradingOpenScheduler` | 기동 재개와 매시 보정이 세션과 phase로 다시 건다 | 없음 | 예약 맵 하나(키: 거래일 + 단계)로 합친다 |
| 마감 접수 예약 `reservations` | `TradingCloseScheduler` | 위와 같음 | 없음 | 위와 같음 |
| 리포트 예약 `reportReservations` | 위와 같음 | 위와 같음. 시각이 지났으면 기동 재개가 바로 리포트한다 | 리포트가 재시도 방식으로 돌아 사용자의 장 마감 알림이 빠진다(원장은 정상) | 위와 같음 |
| 보류 리포트 재시도 `reportRetry` | 위와 같음 | 기동 재개와 매시 재시도가 DB(phase, 미리포트일)를 보고 다시 건다 | 재조회가 10분 뒤가 아니라 다음 05분으로 밀린다 | 메모리 유지 |
| 접수 미완료일 `placementMissedDays` | 위와 같음(#13) | **복구하지 않는다** | 리포트가 DONE을 남기므로 하트비트가 정상으로 핑한다. 관리자 알림은 재기동 전에 이미 갔다 | T4는 유지. T7에서 삭제(6절) |
| 미반영 알림 여부 `cutoffAlerted` | 위와 같음(#13) | 복구하지 않는다 | 같은 알림이 한 번 더 간다 | 메모리 유지 |
| 결과 불명 주문 알림 여부 `alerted` | `OrderSubmissionReconciler` | 복구하지 않는다 | 같은 알림이 한 번 더 간다 | 메모리 유지 |

DB에 새로 저장할 상태는 없다.

## 4. T5: 시각 모델

### main 호출처 전수

| 심볼 | main 호출처 | 처리 |
|---|---|---|
| `DstInfo.openBatchMissedAt` | `TradingCycleResponse.forRegistration` (`TradingCycleController`의 등록 응답) | 세션으로 다시 만든다(아래) |
| `DstInfo`의 나머지 public 메서드와 `sessionAt` | 없음 | 삭제 |
| `KstTradeDates.nextTradeDate` | `MarketSessionTimes.nextTradeDate`의 폴백(오늘·내일 세션이 모두 없을 때), `DstInfo` | 폴백 한 줄을 `MarketSessionTimes`로 옮긴다. 04:30 규칙은 남는다 |
| `KstTradeDates.SCHEDULER_RUN_TIME` | `TradingBatchStep.OPEN_TRADE_DATE_CUTOFF` | 상수를 `TradingBatchStep`에 직접 둔다. 값은 바꾸지 않는다 |
| `KstTradeDates.nextTradeDateAt` | `DstInfo` | 삭제 |
| `MarketSession`(DIRECT·BLOCKED) | `DstInfo.sessionAt`, `MetaEnumRegistry`의 `marketSessions` | 삭제. **응답 필드가 사라지므로 ui가 먼저** 참조를 지운다 |

운영 main에는 `TradingOpenScheduler.runNow`의 `KstTradeDates.nextTradeDate`가 하나 더 있다. #4가 없앤다.

테스트 호출처는 `DstInfoTest`, `KstTradeDatesTest`(함께 삭제)와 `TradingPreviewServiceTest`, `StrategyServiceTest`, `OrderCancelServiceTest`, `TradingServiceTest`, `DcaSummaryAssemblerTest`, `VrReconfigureServiceTest`(거래일 계산을 고정 날짜로 교체)다.

### `openBatchMissedAt`

지금은 DST 고정 시각표와 요일만 봐서 **평일 휴장일 저녁에 등록해도 "오늘 개장 주문을 놓쳤다"고 답한다.** 조기 마감일도 구분하지 못한다. 바꾼 뒤의 규칙: 그 거래일의 세션이 있고 지금이 `openAt` 이후면 놓침이다. 세션 조회는 DTO가 아니라 서비스가 하고, 결과를 `StrategyDetail`에 실어 넘긴다. 세션을 읽지 못하면 등록을 실패시키지 않고 "놓치지 않음"으로 답한다(안내 문구일 뿐이다).

### 수동 실행 차단 구간

새로 만들지 않는다(0절 1번). 1절의 수동 실행 창이 유일한 차단이다.

### 함께 고칠 낡은 서술

`scheduler-time-table.md` 참고 절의 "내부 대기 로직", `MockBrokerAdapter`와 `TradingBatchStep`의 `DstInfo`·`KstTradeDates` 주석.

## 5. T7: phase와 락

**phase.** `STARTED`는 남긴다(0절 3번). `PLANNED`는 접수 전 대기가 있던 때의 값이라 없앤다. `phase` 컬럼에는 CHECK 제약이 없지만 읽을 때 `valueOf`가 모르는 값에서 예외를 던진다. 그래서 두 번에 나눈다.

1. T7 배포: `PLANNED`를 쓰지 않는다. enum 상수는 남겨 이전 이미지가 남긴 행을 읽는다.
2. 그다음 아무 배포: enum 상수를 지운다. 배치가 phase를 읽는 거래일은 어제·오늘·내일뿐이다. 과거 행을 읽는 화면이 없는지 그때 다시 확인한다.
   - 실행(2026-12-28, `duet/refactor/06-t7-drop-planned-phase`): `trading_batch_run`을 읽는 곳은 `TradingBatchRunPersistenceAdapter.findPhase(job, 거래일)` 하나다. 과거 행을 읽는 화면은 없다. #24 배포 뒤 거래일이 하루 이상 지난 다음에 내보내고, 그 전에 운영에서 최근 3일 거래일의 `PLANNED` 행이 0건인지 본다(#24 전 이미지가 접수 직전에 끊기면 남는다).

**락.** 개장 2시간·마감 3시간 TTL이 성공 뒤에도 남아 그동안 수동 재실행이 막힌다. 실행 중복은 phase와 주문 슬롯이 막으므로, 접수 락도 리포트 락처럼 **끝나면 바로 푼다**. 비정상 종료한 프로세스의 락은 기동 재개가 인수한다. TTL은 실행 시간의 상한 역할만 남으므로 30분으로 줄인다. 운영 로그의 실제 소요 시간을 보고 확정한다.

- 전제: 자동 실행이 끝난 뒤 다시 발화해도 phase가 막는다(O1·C1). 수동 실행은 DONE 뒤에도 다시 돌 수 있게 되는데, 이것은 판정표가 이미 허용한 동작이고 지금은 락 때문에 되지 않던 것이다. 동작 변경이므로 8절에서 승인받는다.

`REPORT_RETRY_AFTER`(40분)는 `trading-windows` 파일과 `TradingWindowsFileTest`가 쓰므로 남긴다.

## 6. T7: 하트비트 하루 1회 (D2)

매일 KST 07:30에 직전 거래일(오늘 날짜)의 개장과 리포트가 모두 끝났거나 휴장이면 한 번 핑한다.

| 오늘 세션 | OPEN phase | CLOSE phase | 핑 |
|---|---|---|---|
| 없음(휴장·주말) | — | — | 보낸다 |
| 있음 | DONE | DONE | 보낸다 |
| 있음 | 그 외 | 그 외 | 보내지 않는다 |
| 조회 실패(캘린더 미적재) | — | — | 보내지 않는다 |

- 지금의 단계별 핑과 슬롯 핑 5곳(`pingOpen` 2곳, `pingClose` 3곳)을 모두 없앤다. `HeartbeatPort`의 메서드도 하나가 된다.
- `placementMissedDays`는 없앤다. 하트비트는 "프로세스가 죽어 알림조차 못 보낸 경우"를 잡는 용도이고, 접수 미완료는 이미 관리자 알림으로 간다. 대신 접수 미완료 + 리포트 완료인 날에도 핑이 간다(8절 결정 2).
- 07:23에 시작하는 배포가 07:30을 가리면 핑이 빠진다. healthchecks의 grace를 30분으로 두고, 기동 시각이 07:30~07:55면 기동 직후 한 번 판정해 메운다. 또는 배포를 07:40 뒤에 시작한다. **간단한 쪽은 배포 시각을 피하는 것이다.**
- **사용자 작업**: healthchecks.io에서 개장·마감 체크 2개를 "매일 07:30 KST, grace 30분" 하나로 바꾼다. 순서는 새 체크 생성 → T7 배포(새 핑 URL) → 첫 핑 확인 → 옛 체크 삭제다.

### T7 구현 결과 — 5·6절과 다른 점

- 핑은 07:30이 아니라 **07:35**에 보낸다. healthchecks는 슬롯보다 먼저 온 핑을 그날 몫으로 세지 않는다(2026-11-26에 이 때문에 DOWN이 났다). 체크 설정은 그대로 "매일 07:30 KST, grace 30분"이다. 피할 배포 시각은 07:30~07:40이다.
- 환경변수는 `HEARTBEAT_URL` 하나다. 배포 전에 kista-infra 비밀값에 새 체크의 핑 URL을 넣고, 첫 핑을 확인한 뒤 옛 체크와 `HEARTBEAT_OPEN_URL`·`HEARTBEAT_CLOSE_URL`을 지운다.
- 락 TTL은 접수와 리포트 모두 30분이다(임시값). 배포 전에 운영 로그에서 개장·마감 접수와 리포트의 실제 소요 시간을 보고 확정한다. 30분을 넘긴 실행은 직렬 실행기가 겹침을 막지만, 그동안 수동 요청의 사전 판정은 `ALREADY_RUNNING` 대신 접수로 답한다.
- 락을 바로 풀어 개장이 끝난 직후 수동 재실행도 통과한다(전에는 2시간 뒤부터 가능했다). 접수된 주문은 다시 내지 않지만 개장 알림은 다시 가고, 취소한 주문은 `decisions.md` "같은 날 재실행은 취소한 주문도 다시 만든다"대로 다시 만든다. 재실행이 실패하면 DONE이 덮여 그날 핑이 빠진다(실패 알림은 따로 간다).

## 7. 수동 실행 응답과 14 T7

### 응답 모양 (ui 10의 13)

`POST /api/admin/scheduler/open`, `POST /api/admin/scheduler/close`에만 적용한다. 수집 3종은 지금의 202를 유지한다.

```json
{ "accepted": false, "reasonCode": "OUTSIDE_WINDOW", "tradeDate": "2027-01-26", "windowStart": "2027-01-26T04:30:00+09:00", "windowEnd": "2027-01-26T05:50:00+09:00" }
```

| reasonCode | 언제 | HTTP |
|---|---|---|
| `null` | 접수함. 실행은 비동기 | 202 |
| `HOLIDAY` | 오늘·내일 거래일에 세션이 없음 | 200 |
| `OUTSIDE_WINDOW` | 1절의 수동 창 밖. `windowStart`·`windowEnd`는 가장 가까운 창 | 200 |
| `ALREADY_RUNNING` | 락이 잡혀 있음 | 200 |
| `REPORT_PENDING` | 마감 접수가 끝나 리포트를 기다림(M3) | 200 |
| `CALENDAR_UNAVAILABLE` | 세션을 읽지 못함 | 200 |

- 응답 전에 판정표를 한 번 돌리고 락을 읽는다. 실행 스레드가 실행 직전에 다시 판정하므로, 그 사이 상황이 바뀌면 `accepted: true`를 준 뒤에도 실행되지 않을 수 있다. 그때는 지금처럼 관리자 알림이 간다.
- 거절도 감사 로그(`SCHEDULER_TRIGGER`)에 남기고 `reasonCode`를 함께 적는다.
- `reasonCode`는 enum이므로 문구를 `GET /api/meta`에 싣는다. ui는 문구를 하드코딩하지 않는다.
- 락 조회에는 `SchedulerLockService`에 읽기 메서드 하나가 필요하다.

### 14 T7 (접수 직전 재조회 삭제)

T4와 같은 배포에 넣지 않는다. T4는 "언제 시작하나"만, 14 T7은 "접수할 때 어떤 가격을 쓰나"만 바꾼다.

- T2·T3으로 배치 안의 대기가 없어져, 계획에 쓴 가격과 접수 직전에 다시 읽은 가격의 차이는 계획에 걸린 시간뿐이다.
- 조회는 전일 종가까지 가져오는 `TradingPriceFetcher.loadPriceContext` 하나만 남긴다. `reloadPlacementPrices`와 호출 2곳(`TradingService`의 마감 접수·개장 접수), 실패 시 폴백을 지운다. BUY 캡은 `CycleState.startPrice`로 계산한다.
- 달라지는 것: 재조회가 하던 "실패하면 한 번 더 시도"가 첫 조회에만 남는다. #8-1이 첫 조회에 1초 뒤 재시도를 넣었으므로 보호는 유지된다.
- 배포 전 확인: 최근 거래일의 계획 시각과 접수 시각의 간격을 로그에서 읽는다. 1분을 넘는 날이 있으면 진행하지 않고 보고한다.
- 함께 고칠 곳: `flows.yml`의 `TradingPriceFetcher#reloadPlacementPrices` 2곳, `TradingPriceFetcherTest`의 재조회 테스트, `TradingServiceTest`의 재조회 시나리오, `CycleState`의 주석.

## 8. 확정된 결정 (2026-12-23 사용자 승인)

| # | 내용 | 확정 |
|---|---|---|
| 1 | 실패한 개장·마감 접수를 매시 보정이 자동으로 다시 실행할지. 05분은 마감 접수 창에 걸리지 않아 개장에만 효과가 있다 | 하지 않는다. 실패는 알림으로 오고 수동 실행이 있다 |
| 2 | 접수 미완료 + 리포트 완료인 날에도 하루 1회 핑을 보낼지(6절) | 보낸다. 관리자 알림이 따로 간다. T7에 넣는다 |
| 3 | 재기동 때 개장이 접수 도중(PLACING) 끊겼고 창도 지났으면 이중 접수 확인 알림을 낼지 | 낸다. T4에 넣었다 |
| 4 | 접수 락을 끝나면 바로 풀지(5절). DONE 뒤 수동 재실행이 실제로 가능해진다 | 푼다. T7에 넣고 T4에서는 TTL을 유지한다 |
| 5 | healthchecks 체크 변경 시각(6절) | T7 배포 직전에 사용자가 한다 |
| 6 | 접수 뒤 ~ 리포트 전 재기동 실험(06 T4의 관찰 조건) | 운영에서 하지 않고 통합 테스트(`TradingBatchRestartIT`)로 대신한다 |

### T4 구현 결과 — 1~3절과 다른 점

설계는 컴파일하지 못한 통합본으로 썼다. 실제 기준(#4·#4-1·#7-1·#8-0·#13·#15를 합친 코드)과 대조해 아래처럼 정했다.

- 예약 발화가 마감 창을 놓쳤을 때의 문구는 표의 "[재개 불가]"가 아니라 지금 문구 "[마감 접수 불가] 접수 창 밖 또는 거래일 경과"를 유지했다(기존 알림 문구를 바꾸지 않는다).
- 수동 마감이 휴장일이면 지금까지 아무 알림이 없었다. 표대로 "[마감 접수 불가] 휴장"을 보낸다.
- 매시 보정이 예약 시각 직전(1분 안)에 걸리면 표가 Run이다. 보정은 실행하지 않으므로 이미 걸린 예약을 그대로 둔다. 개장 시각이 앞당겨진 뒤 새 창이 이미 열린 날도 옛 시각의 예약이 늦게라도 접수한다(전에는 취소만 하고 접수가 빠졌다).
- 마감 재개의 이중 접수 경고가 두 번(재개기와 실행 골격) 가던 것을 한 번으로 줄였다. 예약 발화 개장도 PLACING이면 경고한다.
- 수동 마감의 거절 판정은 개장처럼 직렬 실행 안에서 한 번만 하고, 거절은 락을 잡지 않는다.
- 도달할 수 없던 "[재개 불가] trading-close 리포트 거래일 불일치" 알림은 없앴다.
- 실행 직전 재판정이 거절하면(직렬 대기 중 창이 지난 경우) 판정 알림과 잡 실패 알림이 함께 간다. 개장 예약은 전부터 그랬고, 마감 예약·재개도 같아졌다.
- 결정 3의 경고는 PLACING만 본다. 접수가 예외로 실패한 날(실패 알림이 이미 감)도 PLACING이 남으므로, 그날 창이 지난 뒤 재기동하면 다시 알린다.

## 9. 브랜치와 배포 자리

일정 문서의 마지막은 #14(R7, 1-9)이고 관찰은 1-13 아침에 끝난다(2026-12-23 기준, 일정이 바뀌면 일정 문서가 우선). 아래 1~5번 날짜는 제안이고, 승인 전에는 일정에 넣지도 push하지도 않는다. R7 뒤 고유 커밋만 새 패키지 이름으로 옮긴다.

| 순서 | 브랜치 | 내용 | 매매 동작 | 제안 자리 | 관찰 |
|---|---|---|---|---|---|
| 0 | `fix/trading-batch-failure-alert`, `fix/manual-run-lock-alert` | 0단계: 알림 누락 수정 2건(구현됨) | 안 바뀜 | 확정: 12-25(금) 12:17(#4-1), 12-31(목) 14:17(#13) | 관리자 알림 |
| 1 | `refactor/06-t4-batch-scheduler` | 스케줄러 3개를 하나로, 판정표에 M3 추가, 결정 3 | 시작 시각 최대 1분 차이(재기동 때만) | 1-23(토) 10:17 | 2거래일(1-26, 1-27 아침) |
| 2 | `refactor/14-t7-single-price-fetch` | 접수 직전 재조회 삭제 | 접수 가격 기준 | 1-28(목) 10:17 | 1거래일 |
| 3 | `feat/admin-manual-run-response` | 7절 응답 | 안 바뀜 | 1-28(목) 14:17. 짝 ui는 이 뒤 | 없음 |
| 4 | `refactor/06-t5-session-time-model` | `DstInfo`·`KstTradeDates`·`MarketSession` 삭제, `openBatchMissedAt` | 안 바뀜 | 1-30(토) 10:17. ui의 `marketSessions` 참조 삭제가 먼저 | 1거래일 |
| 5 | `refactor/06-t7-cleanup` | `PLANNED` 쓰기 중단, 락 즉시 해제, 하트비트 하루 1회 | 락 해제 시점 | 2-3(수) 10:17 | 1거래일 + 07:30 핑 |

- 1번은 주말이라 첫 미국 세션까지 확인할 시간이 있다.
- 2번이 1번보다 먼저 나가면 `TradingService`와 스케줄러 변경이 섞여 이상의 원인을 가르기 어렵다.
- 07 T7(테스트 헬퍼 정리)은 5번 뒤다.
- 다른 후속(RT 절대 만료, 런타임 설정 옛 테이블 정리)의 자리는 정하지 않았다. 날짜가 겹치면 그쪽과 조정한다.

### 0단계 브랜치의 충돌

- `fix/trading-batch-failure-alert`(기준 83f6aa17e): `SchedulerNotifier`와 그 테스트, `modules/api/notify.md`가 #4와 충돌한다. #4의 `FAILURE_ONLY_JOBS`(캘린더 잡만 실패 알림)는 이 변경에 포함되므로, 합칠 때 "매매 잡은 실패만 알린다" 한 줄로 바꾸고 `FAILURE_ONLY_JOBS`를 지운다.
- `fix/manual-run-lock-alert`(기준 #13의 2d99275bc): `TradingOpenScheduler.runNow` 한 곳이 #4의 구현과 충돌한다. #4의 본문을 쓰고 `tryRunJob`의 반환값이 false일 때 알리는 줄만 더한다.
