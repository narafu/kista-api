## com.kista.api.finance (`:api`)

Spring Modulith 모듈(CLOSED) — 가계부 애그리게이트. 장부·마감·참조 불변식은 `finance-rules.md`.

- `domain/model/`: record + Command + `FinanceCategoryNode`(트리 조립) + `FinanceScope`(요청자 장부 범위). app이 쓰는 enum만 "api"로 공개
- `application/port/output/`: `*Port` — 비공개
- `application/event/`: `FinanceRegistrationReminderDueEvent(userId, title, body)`("events") — 구독은 같은 모듈 `FinanceReminderChannelNotifier`
- `application/service/`: 애그리게이트별 `Finance*Service`·`AssetSnapshotService`·`MonthlyClosingService`·`BulkFinanceRegisterService`. 내부 헬퍼는 package-private — `FinanceAccessSupport`(범위 해석·접근 검사), `GroupShareSupport`(공유 전환·해제), `GroupMembershipSupport`, `MonthlyClosingGuard`
- `adapter/in/web/`: 컨트롤러 + `dto/` + `FinanceCsv`. `AdminFinanceCategoryController`는 경로만 `/api/admin/**`이고 finance 소유
- `adapter/in/schedule/`: `FinanceRegistrationReminderScheduler`
- `adapter/in/event/FinanceUserCascadeListener`: `UserDeletedEvent`(AFTER_COMMIT, REQUIRES_NEW) → `FinanceUserDataEraseService`(한 트랜잭션). FQCN·메서드명이 EPR listener_id라 개명·이동 시 docker-infra.md "배포 직전 EPR 정리 런북" 확인
- `adapter/out/notify/FinanceReminderChannelNotifier`: 동기 `@EventListener`(EPR 행 없음). 설정 게이트·채널 라우팅은 notify `UserChannelNotifier`에 위임
- `adapter/out/user/UserModuleFinanceMemberAdapter`: `FinanceMemberPort` 구현 — finance → user import가 있는 유일한 파일
- `adapter/out/persistence/`: Entity + `*JpaRepository` + `*PersistenceAdapter`

### 등록 리마인더
`FinanceRegistrationReminderNotifier`가 ACTIVE 사용자 중 이번 달 등록이 없는 사람에게 이벤트를 낸다. 문구는 아이콘 `📒 `까지 finance 소유다. finance는 알림 설정을 읽지 않으므로 알림을 끈 사용자도 조회한다 — 소규모 전제이고, 커지면 `FinanceMemberPort`에 알림 활성 사용자 id 조회를 추가한다.

### 모듈 의존
- `finance → notify`: `adapter/out/notify`의 `UserChannelNotifier`("api") 하나뿐. notify는 finance를 모른다
- `finance → user`: `FinanceMemberPort`(ACTIVE 사용자 id·존재·닉네임) 뒤 어댑터 하나뿐. 사용자 정보가 더 필요하면 이 포트에 메서드를 추가한다. 사용자 설정·수신자 정보는 읽지 않는다
