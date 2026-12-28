# 알림 묶음별 켜기·끄기 구현 계획

**Spec:** `docs/superpowers/specs/2026-12-23-notification-groups-design.md`. 이 세션에서 직접 구현하고 끝에 별도 검토자가 전체를 본다.

1. **모르는 유형 무시(먼저 단독 배포 가능한 커밋)** — `NotificationType.tryParse(String): Optional<NotificationType>`(`NotificationChannel.tryParse`와 같은 모양). `UserSettingsPersistenceAdapter`의 단건·배치 조회가 모르는 유형 행을 건너뛴다. 테스트: 단건·배치 모두 모르는 유형이 섞여도 아는 유형 값은 유지된다.
2. **묶음 확장** — `CYCLE_ALERT`·`PROBLEM_ALERT`·`API_KEY_ALERT` 추가, `TradingUserNotificationAdapter.notify(profile, type, title, text)`에서만 설정을 확인한다. `TradingReportReadyEvent.reportEnabled` 제거. 테스트: 모든 알림 × 모든 유형 조합에서 자기 유형을 껐을 때만 텔레그램·푸시가 둘 다 멈춘다. 결산을 꺼도 SSE는 간다.
3. **문서·지시문** — `notify.md`, `flows.yml`, OpenAPI 스냅샷, ui 세션 지시문.
