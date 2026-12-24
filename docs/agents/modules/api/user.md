## com.kista.api.user

Spring Modulith 모듈(CLOSED) — 가입·승인·프로필·설정 + JWT/RefreshToken/블랙리스트/카카오 OAuth. "events" NamedInterface + 타입 단위 "api"(`UserService`·`UserSummaryPort`·`UserSummary`·`TelegramBotInfoPort`·`User.AlreadyActiveException`), 나머지 service·adapter·config internal.

- `NotificationChannel`은 `com.kista.shared.kernel` 소유(tradingcore가 참조해 user로 옮길 수 없다, R4 재판정). `UserRole`·`UserStatus`는 `api.user.domain.model` 소유. `User.DEFAULT_CHANNEL = NotificationChannel.FCM`을 서비스·컨트롤러에서 하드코딩하지 않는다.
- `UserService.changeRole`은 역할 저장과 `RedisBlacklistAdapter.markClaimsChanged`(기존 AT 무효화)를 user가 캡슐화한다. 승인·반려·재신청·시드 승격(`AdminSeedPromoter`)도 같은 장치를 쓴다(AT `status` 클레임, 반려는 RT 유지). 거절은 PENDING만, 역할 변경은 ACTIVE만 받고, 마지막 ACTIVE ADMIN의 강등·삭제·탈퇴는 관리자 행을 비관적 잠금으로 세어(`UserPort.lockAndCountActiveAdmins`) 막는다. 본인 강등·감사 로그는 ops `AdminService` 몫이다.
- `ApprovalPolicyPort`(가입 승인 필요 여부 FOR UPDATE 락 조회)는 user가 정의하고 admin이 구현하는 포트 역전이다. `ApprovalRequirementDisabledEvent`는 admin이 발행하고 user `ApprovalRequirementDisabledListener`(AFTER_COMMIT, REQUIRES_NEW)가 PENDING 사용자를 `UserService.approve`로 전원 승인한다(이벤트 소유 이유는 `package-info`).
- `UserPort.findIdsByStatus`는 전 사용자 순회용이다(finance `FinanceMemberAdapter.activeMemberIds()`가 위임).
- `UserCascadeDeleter`(`deleteMe`/`AdminService.deleteUser` 공통)는 cascade를 전부 `UserDeletedEvent`로 처리한다(직접 포트 호출 0 — 모듈 순환 제거, EPR 재시도). trading-core 쪽은 커밋 뒤 돌아 탈퇴 응답 때 계좌 삭제가 미완료일 수 있다.
- 탈퇴 30일 뒤 `WithdrawnUserPurgeScheduler`가 `WithdrawnUserPurger`로 users의 개인정보 컬럼을 비우고(`kakao_id`는 `deleted:<id>`, 행은 유지) 같은 트랜잭션에서 `WithdrawnUserPurgeEvent`를 발행한다. finance·trading-core의 탈퇴 리스너가 받아 정리한다. users에 개인정보 컬럼을 추가하면 `anonymizeWithdrawn`에도 더한다.
- `AdminSeedPromoter`는 별도 빈이다 — `UserService.login()`이 `NOT_SUPPORTED`라 그 안에서 저장하면 트랜잭션 경계가 어긋난다.
- `TradingUserProfileService`는 trading-core가 정의한 `TradingUserProfilePort`의 구현이다(포트 역전). trading-core는 사용자·설정·알림 채널을 복제본 없이 이 포트로 root 원본에서 읽는다(탈퇴 사용자는 빈 값). 알림 발송 때의 수신자 조회는 api.notify가 `UserPort`로 직접 한다. 활성 사용자 목록(`findActiveUserIds`)은 전략 조회 필터로도 쓴다.
- `UserDeletedEvent`는 같은 애플리케이션의 trading-core 리스너(`TradingUserCascadeListener`)가 직접 받는다 — 리스너 실패는 publication FAILED로 남아 trading `UserEventResubmitScheduler`(worker)가 재발행한다. 발행 지점은 전부 트랜잭션 안이어야 한다(밖이면 커밋을 기다리지 않고 즉시 실행된다).
- `JwtAuthFilter`/`InternalTokenAuthFilter`/`SecurityConfig`/`JwtDecoderConfig`는 `com.kista.shared`의 `platform.security`에 있다 → `modules/shared/platform.md`. `RedisBlacklistAdapter`는 platform `RedisTokenBlacklistReader`를 상속한다(읽기 3종은 베이스, 쓰기 3종만 여기).

### Refresh Token 회전(RTR)
- 후계 RT는 결정적이다: `RefreshTokenSuccessorDeriver`가 `base64url(HMAC(HMAC(aesKey, "kista-rt-successor-v1"), rawRT))`로 유도한다. 같은 RT를 재제시(응답 유실 재시도·동시 경쟁 패자)하면 회전 후 1일(`RETRY_WINDOW`) 안일 때 같은 후계를 반환하고 재-insert하지 않는다. 넘으면 이 기기만 401이고 미사용 후계를 지운다(전체 폐기 없음).
- 후계를 이미 쓴 뒤(`rotated_at` 있음) 회전 RT를 재제시하면 재사용 공격으로 보고 전체 RT·AT와 푸시 등록(`UserSessionsRevokedEvent`)을 지운다. 단 회전 후 `RT_GRACE`(60초) 안이면 연속 회전으로 보고 체인(최대 5단계)을 따라가 첫 미사용 후계를 반환한다(체인 도중 행이 없으면 이 기기만 401). 후계가 없으면(로그아웃·재로그인으로 삭제) 이 기기만 401이고 폐기하지 않는다.
- 로그아웃은 제시된 RT와 그 후계를 모두 지운다. Redis 장애로 AT를 차단하지 못해도 RT 삭제는 커밋한다.
- 로그아웃·전체 폐기·탈퇴는 `UserSessionsEndedEvent`로 체결 스트림을 닫는다. 로그아웃의 사용자는 RT 행, 없으면 AT의 sub다.
- 다시 로그인하면 요청 쿠키에 실린 RT(와 그 후계)만 지운다. User-Agent는 기기를 구분하지 못해(같은 기종·브라우저) 삭제 조건으로 쓰지 않는다. 쿠키가 없으면 아무것도 지우지 않고, 남은 RT는 쓰지 않으면 `expires_at`에 만료된다. kista-ui 콜백이 쿠키를 넘겨야 한다.로그인 유지는 최대 90일(`TokenConstants.SESSION_MAX`)이다. 회전이 `session_started_at`을 이어받고 `expires_at`과 쿠키 수명을 거기서 자른다.
- 회전 행은 `expires_at`까지 보존한다(재시도·탐지용 — 회전 RT 정리 스케쥴러 없음). 키가 AES 키 파생이라 AES 키를 교체하면 교체 전 회전 RT의 재시도는 이 기기 401이 된다.

### 반려·재신청
- 반려는 사유를 받지 않고 알림은 고정 문구다.
- 재신청 쿨다운 SSOT는 `User`(`reapplyAvailableAt`·`requireReapplyAllowed`, PENDING 1h·REJECTED 24h). `UserResponse.reapplyAvailableAt`로 ui에 내려간다(승인 불필요면 null)
