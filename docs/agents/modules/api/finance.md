## com.kista.api.finance

Spring Modulith 모듈(CLOSED) — 가계부 애그리게이트. 장부·마감·참조 불변식은 `finance-rules.md`, 입력 검증·일괄 등록·표시는 `finance-input.md`.

- `domain/model/`: record + Command + `FinanceCategoryNode`(트리 조립) + `FinanceScope`(요청자 장부 범위). app이 쓰는 enum만 "api"로 공개
- `application/event/`: `FinanceRegistrationReminderDueEvent(userId, title, body)`("events") — 구독은 같은 모듈 `FinanceReminderChannelNotifier`
- `application/service/`: 애그리게이트별 `Finance*Service`·`AssetSnapshotService`·`MonthlyClosingService`·`BulkFinanceRegisterService`, 읽기 전용 `FinanceFlowQueryService`(수입·소비·저축 집계)·`AssetSnapshotQueryService`(자산 목록·집계·표시 보강). 내부 헬퍼는 package-private — `FinanceAccessSupport`(범위 해석·접근 검사), `GroupShareSupport`(공유 전환·해제), `GroupMembershipSupport`, `MonthlyClosingGuard`, `FinanceCategoryLookup`(집계용 카테고리 보충)
- `adapter/in/web/`: 컨트롤러 + `dto/` + `FinanceCsv`. `AdminFinanceCategoryController`는 경로만 `/api/admin/**`이고 finance 소유
- `adapter/in/schedule/`: `FinanceRegistrationReminderScheduler`·`FinanceInvitationCleanupScheduler`(끝난 지 30일 지난 초대 삭제)·`FinanceDeletedAccountCleanupScheduler`(지운 지 30일 지난 계좌의 계좌번호 비우기)
- `adapter/in/event/FinanceUserCascadeListener`: `UserDeletedEvent`(AFTER_COMMIT, REQUIRES_NEW) → `FinanceUserDataEraseService`(한 트랜잭션). FQCN·메서드명이 EPR listener_id라 개명·이동 시 docker-infra.md "배포 직전 EPR 정리 런북" 확인
- `adapter/out/notify/FinanceReminderChannelNotifier`: 동기 `@EventListener`(EPR 행 없음). 설정 게이트·채널 라우팅은 notify `UserChannelNotifier`에 위임
- `adapter/out/user/FinanceMemberAdapter`: 사용자 조회 — finance → user import가 있는 유일한 파일
- `adapter/out/persistence/`: 애그리게이트별 `*Store`(인터페이스 없이 서비스가 직접 주입) + package-private Entity·`*JpaRepository`. 그룹·멤버·초대는 `FinanceGroupStore` 하나가 맡는다

### 등록 리마인더
`FinanceRegistrationReminderNotifier`가 가계부를 쓰는데(내 개인 ∪ 현재 그룹 기록이 한 번이라도 있음) 이번 달 등록이 없는(현재 그룹원 개인 기록까지 봐도 없음) ACTIVE 사용자에게 이벤트를 낸다. 문구는 아이콘 `📒 `까지 finance 소유다. finance는 알림 설정을 읽지 않으므로 알림을 끈 사용자도 조회한다 — 소규모 전제이고, 커지면 `FinanceMemberAdapter`에 알림 활성 사용자 id 조회를 추가한다.

### 그룹 초대·이탈·탈퇴
- 초대 수락은 대기·만료 전 조건부 UPDATE를 멤버 추가보다 먼저 한다(동시 수락은 하나만 통과, 나머지 409). 발급자가 아직 그 그룹 멤버일 때만 된다
- 나간 사람이 발급한 대기 초대는 만료한다. 해체된 그룹에 남은 멤버십은 수락·첫 초대 때 정리한다(1인1그룹 유니크가 막지 않게)
- 탈퇴: 멤버십 정리·OWNER 승계 → 그룹 카테고리·공유 계좌·예산을 현재 OWNER에게 인계(`FinanceGroupStore.findHandovers`인계(이미 지운 계좌는인계(계좌는 번호·명의·메모를 비우고 넘긴다, `FinanceGroupPort.findHandovers` — 이미 떠난 그룹 몫 포함, 활성 OWNER가 없는 그룹 몫은 인계하지 않고 지운다) → 거래·자산(그룹 공유분도 입력자 기준)과 남은 개인 데이터 삭제. 다시 돌려도 결과가 같다
- 탈퇴 30일 뒤(`WithdrawnUserPurgeEvent` → `purgeUserData`): 탈퇴자가 입력한 소프트 삭제 행·초대·개인 마감을 하드 삭제한다. 다른 사용자가 참조하는 계좌(계좌번호·명의·메모는 비움)·카테고리는 남긴다
- 계좌 삭제는 요청자가 볼 수 있는 활성 자산 기록이 연결돼 있을 때만 409. 볼 수 없는 연결은 막지도 끊지도 않는다

### 모듈 의존
- `finance → notify`: `adapter/out/notify`의 `UserChannelNotifier`("api") 하나뿐. notify는 finance를 모른다
- `finance → user`: `FinanceMemberAdapter`(ACTIVE 사용자 id·존재·닉네임) 하나뿐. 사용자 정보가 더 필요하면 이 어댑터에 메서드를 추가한다. 사용자 설정·수신자 정보는 읽지 않는다
- `finance → ops`: 관리자 시스템 카테고리 변경 감사 이벤트 `AdminActionPerformedEvent` 하나뿐
