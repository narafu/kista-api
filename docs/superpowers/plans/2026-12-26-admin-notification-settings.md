# 관리자 알림 설정 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 관리자마다 알림 수단·전용 봇·종류를 화면에서 정하고, kista-api가 텔레그램 환경변수 없이 뜨게 한다.

**Architecture:** 설정은 `api.user`가 새 테이블에 저장하고 `AdminNotificationSettingsPort`로 `api.notify`에 받는 사람을 준다. 관리자 알림의 유일한 통로 `TelegramAdapter`를 `AdminNotifier`로 바꿔 받는 사람마다 종류와 수단을 거른다. 마지막에 `TelegramProperties`를 지운다.

**Tech Stack:** Java 25, Spring Boot 4, Spring Modulith, JPA/Flyway(PostgreSQL), Redis, FCM, JUnit 5 + Mockito

**Spec:** `docs/superpowers/specs/2026-12-26-admin-notification-settings-design.md`

## Global Constraints

- 받는 사람: 역할 ADMIN이고 상태 ACTIVE인 회원. 설정 행이 없으면 수단 `FCM`, 모든 종류 켜짐.
- 봇 토큰·채팅 ID는 응답과 로그에 싣지 않는다. DB에는 `AesStringConverter` 암호문만 저장한다.
- 발송 실패는 관리자별·수단별로 격리하고 호출자로 전파하지 않는다.
- 지표 이름 `telegram.send.failures`와 태그 `target`(`admin`·`user`), `reason`은 그대로다.
- `api.notify`는 `application.service`에 의존하지 않는다(가드 `notify_must_stay_pure_outbound_gateway`). `@Transactional` 안에서 외부 HTTP를 부르지 않는다.
- 테스트는 새 임시 DB에서만 돌린다: `./gradlew test -Dkista.test-db-name=kistadb_adminnotif`. 공용 `kistadb_test`·`kistadb_it`에는 이 브랜치의 마이그레이션을 적용하지 않는다. `integration` 태스크는 DB 이름이 고정이라 커밋하지 않는 init script(`-I`)로 `kistadb_adminnotif_it`를 넣는다.
- 커밋: author `narafu <narafu@kakao.com>`, 한글 Conventional Commit. push하지 않는다. 별도 검토는 모든 작업 뒤 한 번 한다.
- 문서는 이미 예산을 넘은 파일이 있다(기준 브랜치 상태). 이 작업이 새로 넘기는 파일이 없고 `user.md`는 늘린 만큼 줄인다.

## Review Focus

1. DB가 멈춘 동안 오류 알림이 나야 할 때: 마지막으로 읽은 목록으로 텔레그램이 간다 → Task 3
2. 관리자 한 명의 봇이 차단됐거나 토큰이 폐기됐을 때: 다른 관리자는 정상 수신한다 → Task 3
3. 관리자에서 내려간 뒤 다시 올라갈 때: 옛 봇으로 보내지 않고 기본값에서 시작한다 → Task 1, 2
4. 한글로 된 긴 오류가 푸시로 갈 때: 4KB 한도에 걸려 사라지지 않고 잘려서 간다 → Task 3
5. 봇을 바꿔 연결할 때 새 토큰이 틀렸다면: 기존 연결이 그대로 남는다 → Task 2

---

### Task 1: 설정 도메인과 저장

**Files:**
- Create: `src/main/java/com/kista/shared/kernel/AdminNotificationType.java`
- Create: `src/main/java/com/kista/api/user/domain/model/AdminNotificationSettings.java`
- Create: `src/main/java/com/kista/api/user/application/port/output/AdminNotificationSettingsPort.java`
- Create: `src/main/java/com/kista/api/user/adapter/out/persistence/settings/AdminNotificationSettings{Entity,JpaRepository,PersistenceAdapter}.java`
- Create: `src/main/resources/db/migration/V23__admin_notification_settings.sql`
- Test: `src/test/java/com/kista/api/user/domain/model/AdminNotificationSettingsTest.java`, `.../persistence/settings/AdminNotificationSettingsPersistenceAdapterTest.java`

**Interfaces — Produces:**
```java
public enum AdminNotificationType { ERROR("오류·경보"), SIGNUP("가입 신청"), SYSTEM("작업·안내"); /* getLabel() */ }

public record AdminNotificationSettings(UUID userId, NotificationChannel channel, @Nullable String telegramBotToken,
        @Nullable String telegramChatId, @Nullable String telegramBotUsername, Set<AdminNotificationType> disabledTypes) {
    static AdminNotificationSettings defaultFor(UUID userId);          // FCM, 빈 disabledTypes
    AdminNotificationSettings withTelegram(String botToken, String chatId, String botUsername); // channel.withTelegram()
    AdminNotificationSettings withoutTelegram();                       // 봇 3필드 null, channel.withoutTelegram()
    AdminNotificationSettings withChannel(NotificationChannel channel); // 봇 없이 텔레그램 포함이면 IAE
    AdminNotificationSettings withType(AdminNotificationType type, boolean enabled);
    boolean hasTelegramBot();
    boolean isEnabled(AdminNotificationType type);
    boolean isOff();                                                   // 수단 NONE이거나 모든 종류 꺼짐
}

public interface AdminNotificationSettingsPort { // "api" NamedInterface — notify가 받는 사람을 읽는다
    AdminNotificationSettings findOrDefault(UUID userId);
    List<AdminNotificationSettings> findActiveAdmins(); // ADMIN·ACTIVE 전원, 행이 없으면 기본값
    void save(AdminNotificationSettings settings);
    void deleteByUserId(UUID userId);                   // 행이 없으면 no-op
}
```

- [ ] **Step 1: 실패하는 도메인 테스트** — `AdminNotificationSettingsTest`
  - `기본값은_푸시이고_모든_종류가_켜져_있다`: `channel()==FCM`, 세 종류 모두 `isEnabled` true, `isOff()` false
  - `봇을_연결하면_텔레그램을_더하고_해제하면_뺀다`: FCM → `withTelegram` 뒤 ALL → `withoutTelegram` 뒤 FCM, 봇 3필드 null
  - `봇_없이_텔레그램을_고르면_거절한다`: TELEGRAM·ALL 모두 IAE "텔레그램 봇을 먼저 연결해야 합니다."
  - `수단을_끄거나_모든_종류를_끄면_꺼진_상태다`: 두 경우 `isOff()` true, 한 종류만 꺼지면 false
  - `toString에_봇_토큰이_없다`: 문자열에 토큰 원문이 없다
- [ ] **Step 2:** `./gradlew test -Dkista.test-db-name=kistadb_adminnotif --tests '*AdminNotificationSettingsTest'` → 컴파일 실패
- [ ] **Step 3:** enum과 record 구현. 같은 테스트 → PASS
- [ ] **Step 4: 실패하는 저장 테스트** — `DataJpaTestBase` 상속, `SAME_THREAD`
  - `저장한_값을_그대로_읽고_DB에는_암호문이_있다`: `disabledTypes={SYSTEM}`까지 왕복. `JdbcTemplate`으로 읽은 `telegram_bot_token`이 평문과 다르다
  - `활성_관리자만_돌려주고_행이_없으면_기본값이다`: ADMIN/ACTIVE 행 있음·없음, ADMIN/PENDING, USER/ACTIVE(남은 행 있음), 탈퇴한 ADMIN → 앞의 둘만
  - `삭제하면_기본값으로_돌아간다`
- [ ] **Step 5: V23과 저장소 구현**
```sql
CREATE TABLE public.admin_notification_settings (
    user_id               UUID         NOT NULL,
    notification_channel  VARCHAR(20)  NOT NULL,
    telegram_bot_token    VARCHAR(512),
    telegram_chat_id      VARCHAR(50),
    telegram_bot_username VARCHAR(64),
    error_enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    signup_enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    system_enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT admin_notification_settings_pkey PRIMARY KEY (user_id),
    CONSTRAINT admin_notification_settings_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users (id) ON DELETE CASCADE
);
```
  Entity는 package-private, `BaseAuditEntity` 상속. `save`는 기존 행이 있으면 필드를 바꿔 `created_at`을 지킨다. `findActiveAdmins`는 역할·상태로 회원 id를 읽고 설정을 한 번에 조회한다(쿼리 2번).
- [ ] **Step 6:** 두 테스트 클래스와 `--tests 'com.kista.api.architecture.*'` → PASS. `ApplicationContextLoadTest`의 리포지토리 수를 하나 늘린다
- [ ] **Step 7: 커밋** `feat(user): 관리자 알림 설정을 저장한다`

### Task 2: 설정 API와 권한 변경 정리

**Files:**
- Create: `src/main/java/com/kista/api/user/application/port/output/PushDevicePort.java`, 구현 `src/main/java/com/kista/api/notify/adapter/out/gateway/PushDeviceAdapter.java`(user가 notify를 몰라야 해서 `TelegramBotInfoPort`처럼 뒤집는다)
- Create: `src/main/java/com/kista/api/user/application/service/AdminNotificationSettingsService.java`
- Create: `src/main/java/com/kista/api/user/adapter/in/web/AdminNotificationSettingsController.java`, `dto/AdminNotificationSettingsResponse.java`, `dto/NotificationTypeEnabledRequest.java`
- Modify: `UserService.java`(`changeRole`), `UserCascadeDeleter.java`(중복 import 2줄도 정리), `AuthController.java`, `dto/UserResponse.java`, `api/app/MetaEnumRegistry.java`, `api/app/dto/MetaBundle.java`, OpenAPI 스냅샷, `SecurityRouteTableTest`
- Test: 위 두 클래스의 `*Test`, 기존 `UserServiceTest`·`AuthControllerTest`·탈퇴 테스트

**Interfaces**
- Consumes: Task 1 전부, `TelegramBotInfoPort.getUsername(String)`, 기존 요청 DTO `TelegramUpdateRequest`·`NotificationChannelRequest`
- Produces:
```java
@NamedInterface("api") public interface PushDevicePort {
    Set<UUID> findUserIdsWithDevice(Collection<UUID> userIds); // 토큰이나 FID가 1개 이상인 회원
}
public class AdminNotificationSettingsService {
    AdminNotificationSettings get(UUID adminId);
    boolean noReachableAdmin();             // 받을 수 있는 활성 관리자가 0명(설계 5절 기준)
    void updateTelegram(UUID adminId, String botToken, String chatId); // NOT_SUPPORTED — HTTP 포함
    void removeTelegram(UUID adminId);
    void updateChannel(UUID adminId, NotificationChannel channel);
    void updateType(UUID adminId, AdminNotificationType type, boolean enabled);
    boolean pushEnabled(User user);         // 개인 수단이 FCM 포함 || (ADMIN && 관리자 수단이 FCM 포함)
}
record AdminNotificationSettingsResponse(NotificationChannel channel, boolean hasTelegram, @Nullable String telegramBotUsername,
        Map<String, Boolean> types, boolean noReachableAdmin) // types는 세 종류를 항상 모두 담는다
record NotificationTypeEnabledRequest(@NotNull Boolean enabled)
```

- [ ] **Step 1: 실패하는 서비스 테스트**
  - `봇_검증에_실패하면_기존_연결을_그대로_둔다`: `getUsername`이 IAE → `save` 호출 없음
  - `봇을_연결하면_수단에_텔레그램을_더해_저장한다`
  - `받을_수_있는_관리자가_없으면_noReachableAdmin이다`: 모두 NONE → true, FCM인데 기기 없음 → true, FCM이고 기기 있음 → false, TELEGRAM이고 봇 연결 → false, 기기는 있지만 모든 종류 꺼짐 → true
  - `PushDeviceAdapter`: 토큰만, FID만, 둘 다 없음 → 앞의 둘만 돌려준다(`DataJpaTestBase`)
  - `pushEnabled는_개인이나_관리자_수단_중_하나라도_푸시면_참이다`: (NONE, ADMIN FCM) true, (FCM, ADMIN NONE) true, (NONE, ADMIN TELEGRAM) false, (NONE, USER) false이고 USER면 설정을 조회하지 않는다
- [ ] **Step 2:** 실행 → 실패. **Step 3:** 서비스 구현 → PASS. 로그는 `[userId={}]`로 시작하고 토큰과 채팅 ID를 남기지 않는다
- [ ] **Step 4: 실패하는 컨트롤러 테스트** (`@Import({SecurityConfig.class, JwtAuthFilter.class})`, principal은 UUID)
  - `GET`: 200, `Cache-Control: no-store`, 본문에 `botToken`·`chatId`가 없다, `types`에 ERROR·SIGNUP·SYSTEM
  - `PUT /telegram`·`DELETE /telegram`·`PATCH /channel`·`PATCH /types/SYSTEM`: 204, 로그인한 관리자 id로 서비스 호출
  - `PATCH /types/NOPE`, `PATCH /channel` 값 `NOPE`, `enabled` 누락: 400. `PUT /telegram` 빈 값: 400과 `fieldErrors`의 `botToken`·`chatId`
  - `ROLE_USER`로 다섯 경로 모두 403
- [ ] **Step 5:** 컨트롤러 구현(`/api/admin/notification-settings`, `@EngineEndpoint` 없음, 오류 응답은 기존 advice) → PASS
- [ ] **Step 6: 실패하는 정리·응답 테스트**
  - `UserServiceTest`: ADMIN→USER면 `deleteByUserId` 호출, USER→ADMIN이면 호출 없음
  - 탈퇴 테스트: `deleteCascade`가 `deleteByUserId`를 부른다
  - `AuthControllerTest`: `/me`와 카카오 로그인 응답에 `pushEnabled`
- [ ] **Step 7:** `UserService.changeRole`과 `UserCascadeDeleter`에서 같은 트랜잭션으로 삭제. `UserResponse.from(..., boolean pushEnabled)` 추가(스펙에서 필수 필드). 메타 `adminNotificationTypes` 등록. 스냅샷 갱신
- [ ] **Step 8:** `--tests 'com.kista.api.user.*' --tests 'com.kista.api.app.*' --tests 'com.kista.api.architecture.*' --tests '*OpenApiSpecSnapshotTest'` → PASS
- [ ] **Step 9: 커밋** `feat(user): 관리자가 자기 알림 수단과 종류를 정하는 API를 추가한다`

### Task 3: 관리자별 발송

**Files:**
- Rename: `notify/adapter/out/gateway/TelegramAdapter.java` → `AdminNotifier.java` (테스트 포함)
- Modify: `shared/kernel/AdminNotificationRequestedEvent.java`, 같은 폴더의 `SchedulerNotifier`·`UserStatusNotifier`·`UserDeletedNotifier`·`FcmAdapter`(주석), `TradingAlertNotifier`, `PrivacyAlertNotifier`, `ops/adapter/in/event/AppErrorRaisedListener.java`, `TelegramHttpClient.java`, `UserChannelNotifier.java`, 각 테스트
- Test: `AdminNotifierTest`

**Interfaces**
- Consumes: `AdminNotificationSettingsPort.findActiveAdmins()`, `FcmAdapter.send(UUID, String, String)`
- Produces:
```java
public record AdminNotificationRequestedEvent(AdminNotificationType type, boolean error, String message) {
    static AdminNotificationRequestedEvent error(String message);                         // type=ERROR, error=true
    static AdminNotificationRequestedEvent info(AdminNotificationType type, String html); // error=false
}
class AdminNotifier { void notifyError(Exception e); void notifyInfo(AdminNotificationType type, String html); }
class TelegramHttpClient { enum Target { ADMIN, USER } void sendMessage(Target target, String chatId, String text, String botToken); }
```

종류 배정: `SchedulerNotifier` 완료·건너뜀, 휴장, 탈퇴 완료 → `SYSTEM`. 가입 3종 → `SIGNUP`. 투자금 부족, FIDA 경고 → `ERROR`(`info`로 발행해 오류 로그에는 남기지 않음). 나머지 오류 → `error(...)`.

- [ ] **Step 1: 실패하는 테스트** — `AdminNotifierTest`(기존 `TelegramAdapterTest`의 오류 로그·이스케이프·길이 단언은 유지)
  - `관리자마다_자기_봇과_푸시로_보낸다`: ALL·TELEGRAM·FCM·NONE 네 명 → 텔레그램 2번(각자의 토큰·채팅 ID, `Target.ADMIN`), 푸시 2번(제목 "KISTA 관리자 알림", 본문 평문)
  - `꺼_둔_종류는_보내지_않는다`: SYSTEM만 끈 관리자는 SYSTEM을 받지 않고 ERROR는 받는다
  - `한_관리자나_한_수단이_실패해도_나머지는_보낸다`: 첫 관리자의 텔레그램이 예외 → 그의 푸시와 둘째 관리자 모두 발송, 예외 전파 없음
  - `받는_사람_조회가_실패하면_마지막_목록으로_보낸다`: 1회 성공 뒤 `findActiveAdmins` 예외 → 같은 봇으로 발송. 성공한 적이 없으면 발송 0, 예외 없음
  - `모두_꺼도_오류_로그_이벤트는_발행한다`: `AppErrorRaisedEvent`, `caller`는 "AdminNotifier"
  - `긴_본문은_푸시_한도에_맞게_자른다`: 한글 3,000자 → 푸시 본문 1,000자 이하, 서로게이트 쌍이 갈리지 않는다
- [ ] **Step 2:** 실행 → 실패
- [ ] **Step 3: 구현.** `private volatile List<AdminNotificationSettings> lastKnown = List.of()`에 조회 성공 때마다 넣는다. 푸시 본문 상한은 `MAX_PUSH_BODY_LENGTH = 1_000`(한글 3바이트 기준 3KB). `sendMessage`의 실패 지표는 `target` 인자로 정한다. 이 단계에서 `TelegramHttpClient`의 `adminBot` 필드를 지운다
- [ ] **Step 4:** 발행처 종류 배정과 `KNOWN_CALLERS`(`AdminNotifier`, `ApiExceptionReporter`) 수정. 기존 발행처 테스트의 기대값에 종류를 넣는다
- [ ] **Step 5:** `TelegramHttpClientTest`에 `실패_지표의_target은_호출자가_정한다`(ADMIN→`admin`, USER→`user`)
- [ ] **Step 6:** `--tests 'com.kista.api.notify.*' --tests 'com.kista.api.ops.*' --tests 'com.kista.shared.*' --tests 'com.kista.tradingcore.*notify*' --tests 'com.kista.api.architecture.*'` → PASS
- [ ] **Step 7: 커밋** `feat(notify): 관리자 알림을 관리자마다 정한 수단과 종류로 보낸다`

### Task 4: 환경변수 제거와 문서

**Files:**
- Delete: `src/main/java/com/kista/shared/platform/telegram/TelegramProperties.java`
- Modify: `TelegramConfig.java`, `PlatformAutoConfiguration.java`, `application.yml`·`application-test.yml`의 `telegram` 블록, `.env.example`, `RequiredPropertiesValidationTest`
- Modify(문서): `CLAUDE.md`, `README.md`, `docs/agents/local-dev.md`, `docs/agents/modules/api/{notify,user}.md`, `docs/architecture-map.md`, `deploy/grafana/alerts.md`, `src/test/resources/architecture/flows.yml`, `docs/agents/decisions.md`

- [ ] **Step 1:** `RequiredPropertiesValidationTest`에서 telegram 항목을 빼고, 텔레그램 값 없이 컨텍스트가 뜨는지는 `ApplicationContextLoadTest`가 본다(`application-test.yml`에서 블록을 지웠으므로)
- [ ] **Step 2:** 파일 삭제와 설정 정리. `git grep -nE "TelegramProperties|TelegramAdapter|TELEGRAM_(BOT|CHAT)|telegram\.(bot|chat)" -- . ':!docs/superpowers'` → 로그 마스킹 정규식(`TokenRedactor`) 밖에는 0건
- [ ] **Step 3:** 문서 수정. `local-dev.md`에는 로컬도 관리자 화면에서 테스트 봇을 등록한다고 적는다. `decisions.md`에는 "관리자 알림의 환경변수 예비 경로를 두지 않는다"와 이유(사용자 결정, DB 장애 때는 마지막 목록과 하트비트로 안다)를 적는다
- [ ] **Step 4:** `bash .github/scripts/check-doc-budget.sh` → 기준 브랜치에서 이미 넘던 6개 외에 늘지 않고, 그 6개의 크기도 커지지 않는다
- [ ] **Step 5: 전체 검증.** `./gradlew test`와 `integration`(임시 DB) → 실패 0. `./gradlew bootJar` → 성공. `bash .github/scripts/check-migrations.sh` 통과
- [ ] **Step 6: 커밋** `feat(notify): 관리자 텔레그램 환경변수를 없앤다`

### Task 5: 검토와 넘기기

- [ ] **Step 1:** 브랜치 전체(`premerge/final-with-secret..HEAD`)를 별도 검토자에게 맡기고 지적을 고친다
- [ ] **Step 2:** 로컬에서 앱을 띄워 관리자 토큰으로 다섯 경로를 부르고, 텔레그램 환경변수 없이 기동되는지 본다. 운영 봇은 쓰지 않는다
- [ ] **Step 3:** ui 세션에 확정된 스펙과 SHA를 알린다
- [ ] **Step 4:** api-deploy 세션에 등록을 요청한다: 배포 전 활성 관리자의 푸시 기기 확인(읽기, 없으면 사용자에게 묻기), 고유 커밋, 기준 SHA, root V23, 스펙 변경(추가만), 짝 ui, 선행 #35·#36·#37·#39·#41, 희망 2027-02-20 10:17, 배포부터 봇 등록까지 관리자 텔레그램이 오지 않는 점, infra 환경변수 제거는 배포 확인 뒤라는 점. push는 사용자 승인 뒤에 한다
