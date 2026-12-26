# 관리자 알림 설정 설계

상태: 사용자 승인 (2026-12-26)

## 1. 목적

관리자 알림을 환경변수의 텔레그램 봇 하나가 아니라, 사용자 알림처럼 화면에서 관리한다. 텔레그램을 필수에서 빼고 푸시로도 받을 수 있게 한다.

목표
- 관리자마다 알림 수단(끄기·푸시·텔레그램·모두)과 관리자 알림 전용 봇을 정한다.
- 알림 종류별로 켜고 끈다.
- kista-api는 `TELEGRAM_BOT_TOKEN`·`TELEGRAM_CHAT_ID` 없이 기동한다.

하지 않는 것
- infra 배포 스크립트, GitHub Actions, fida의 텔레그램 환경변수는 그대로 둔다. 앱이 죽었을 때도 가야 하는 알림이다.
- 테스트 발송 버튼, 환경변수 봇으로 대신 보내는 예비 경로.
- 텔레그램 인바운드(`decisions.md`).

되면 안 되는 것
- 관리자가 아닌 사람에게 관리자 알림이 간다.
- 개인 알림 설정을 바꿨는데 관리자 알림이 끊긴다.
- 알림 발송 실패가 매매 흐름을 끊는다.

## 2. 사용자 결정

| 항목 | 결정 |
|---|---|
| 설정 단위 | 관리자마다 따로. 개인 알림 설정과 분리 |
| 환경변수 | 한 번에 제거. 예비 경로 없음 |
| 종류별 켜기/끄기 | 넣는다 |
| 전원 끄기 | 허용한다. 화면에 경고(받을 수 있는 관리자가 없는 경우까지 넓힘 — ui 검토 반영) |
| 테스트 발송 | 넣지 않는다 |

## 3. 검토한 방법

환경변수 제거
- 두 번에 나눠 배포: 끊김이 없지만 배포가 한 번 는다.
- **한 번에 제거(선택)**: 배포는 한 번이다. 봇을 등록할 때까지 관리자 텔레그램이 오지 않는다.
- 예비용 유지: 관리할 곳이 두 군데로 남는다.

저장 위치
- **새 테이블(제안)**: 회원 테이블을 고치는 예약 배포(#30, #31, #37)와 겹치지 않는다.
- `users`에 열 추가: 일반 회원에게 쓰지 않는 열이 생기고 예약 배포와 충돌한다.
- 런타임 설정 JSON: 관리자별 값과 암호문을 담기에 맞지 않는다.

## 4. 동작

### 받는 사람
역할이 ADMIN이고 상태가 ACTIVE인 회원 모두다. 설정 행이 없으면 **푸시, 모든 종류 켜짐**으로 본다(일반 회원의 기본 수단과 같다). 그래서 배포 직후에도 푸시 기기가 등록된 관리자는 알림을 받는다. 개인 수단이 푸시·모두가 아닌 관리자는 지금 ui가 기기를 등록하지 않으므로, ui 배포 뒤 앱을 열고 알림을 허용해야 받는다.

### 종류 (`AdminNotificationType`, `shared.kernel`)

| 코드 | 이름 | 내용 |
|---|---|---|
| `ERROR` | 오류·경보 | 매매·스케줄러 오류, 주문 취소 실패, FIDA 경보(차단·경고), 투자금 부족, 캘린더 변경, 화면 오류 한도 |
| `SIGNUP` | 가입 신청 | 신규 가입, 자동 승인, 재신청 |
| `SYSTEM` | 작업·안내 | 스케줄러 완료·건너뜀, 휴장 안내, 탈퇴 처리 완료 |

`AdminNotificationRequestedEvent`에 종류를 싣는다. 오류 로그 저장 여부(`error`)는 종류와 별개로 유지한다. FIDA 경고와 투자금 부족은 `ERROR`지만 지금처럼 오류 로그에는 남기지 않는다.

### 발송
- 관리자 알림의 유일한 통로인 `TelegramAdapter`를 `AdminNotifier`로 바꾼다. 받는 사람을 조회해 종류를 거르고 텔레그램, 푸시 순으로 보낸다.
- 관리자별, 수단별 실패를 서로 격리하고 호출자로 전파하지 않는다.
- 푸시 제목은 "KISTA 관리자 알림", 본문은 텔레그램 본문을 평문으로 바꾼 값이다. 푸시 데이터 한도(4KB)를 넘지 않게 앞부분만 보낸다.
- 오류 로그 저장은 수신 설정과 무관하게 먼저 한다. 모두 꺼도 관리자 화면의 오류 로그에 남는다.
- **DB 장애:** 받는 사람을 DB에서 읽으므로 DB가 멈추면 알림도 막힌다. 프로세스마다 마지막으로 읽은 목록을 메모리에 두고, 조회가 실패하면 그 목록으로 텔레그램을 보낸다. 재기동 직후 DB가 죽어 있으면 보내지 못한다. 이때는 컨테이너 헬스체크와 하트비트 감시로 안다. 푸시는 기기 등록도 DB에 있어 보내지 못한다.

### 권한이 바뀔 때
- 관리자에서 내려가거나 탈퇴하면 같은 트랜잭션에서 설정 행을 지운다. 다시 관리자가 되면 기본값에서 시작한다.
- 발송 때마다 역할과 상태를 다시 본다. 메모리 목록은 조회 실패 때만 쓴다.

### 푸시 기기
기기 등록은 개인 알림과 관리자 알림이 함께 쓴다. 지금 ui는 개인 수단이 푸시일 때만 기기를 자동 등록하고, 개인 푸시를 끄면 등록을 해지한다. 그대로 두면 관리자 푸시가 끊긴다.
- `GET /api/auth/me`에 `pushEnabled`를 더한다. 개인 수단이나 (관리자면) 관리자 수단 중 하나라도 푸시를 포함하면 true다.
- ui는 자동 등록과 해지를 이 값으로 판단한다.

## 5. API

모두 `/api/admin/**`이라 ADMIN만 부르고, 로그인한 관리자 자신의 설정만 다룬다. web role이 처리한다.

| 메서드 | 경로 | 내용 |
|---|---|---|
| GET | `/api/admin/notification-settings` | `channel`, `hasTelegram`, `telegramBotUsername`, `types`(종류별 켜짐 맵), `noReachableAdmin` |
| PUT | `/api/admin/notification-settings/telegram` | `botToken`, `chatId`. `getMe`로 검증하고 수단에 텔레그램을 더한다. 204 |
| DELETE | `/api/admin/notification-settings/telegram` | 봇을 지우고 수단에서 텔레그램을 뺀다. 204 |
| PATCH | `/api/admin/notification-settings/channel` | `channel`. 봇 없이 텔레그램을 고르면 400. 204 |
| PATCH | `/api/admin/notification-settings/types/{type}` | `enabled`. 204 |

- 봇 토큰과 채팅 ID는 응답에 싣지 않는다.
- `noReachableAdmin`은 실제로 알림을 받을 수 있는 활성 관리자가 한 명도 없을 때 true다. 켜진 종류가 하나 이상이고, 텔레그램을 고르고 봇을 연결했거나 푸시를 고르고 등록 기기가 1대 이상이면 받을 수 있다고 본다.
- 토큰·채팅 ID가 비면 400 `fieldErrors`(`botToken`, `chatId`)이고, 텔레그램이 토큰을 거절하면 `fieldErrors` 없이 `detail`만 준다(개인 봇 등록과 같다).
- 종류 이름은 `/api/meta`의 `adminNotificationTypes`로 준다.
- 본인 설정이라 감사 로그는 남기지 않는다(개인 알림 설정과 같다).

## 6. 저장

root `V23`(예약된 V22 다음. 배포 때 다시 확인한다). 테이블 추가만 하므로 직전 이미지와 호환된다.

`public.admin_notification_settings`
- `user_id` UUID PK, FK `users(id)` ON DELETE CASCADE
- `notification_channel` VARCHAR(20) NOT NULL
- `telegram_bot_token` VARCHAR(512) (AES 암호문), `telegram_chat_id` VARCHAR(50), `telegram_bot_username` VARCHAR(64)
- `error_enabled`, `signup_enabled`, `system_enabled` BOOLEAN NOT NULL DEFAULT TRUE
- `created_at`, `updated_at`

탈퇴는 소프트 삭제라 FK가 동작하지 않으므로 코드에서 행을 지운다.

## 7. 코드 배치

- `api.user`: 도메인 `AdminNotificationSettings`, 저장소, 서비스, 컨트롤러. 봇 검증은 기존 `TelegramBotInfoPort`를 쓴다.
- `api.notify`: `AdminNotifier`. 순수 발송 모듈 규칙을 지킨다.
- `shared.platform.telegram`: `TelegramProperties`를 지운다. 발송 실패 지표의 `target`(admin·user)은 지금 관리자 봇 토큰과 비교해 정하므로, 호출자가 넘기게 바꾼다. 지표 이름과 태그 값은 그대로다.
- 오류 지표의 `caller`는 `TelegramAdapter`에서 `AdminNotifier`로 바뀐다. `AppErrorRaisedListener.KNOWN_CALLERS`와 `deploy/grafana/alerts.md`를 함께 고친다.
- 문서: `CLAUDE.md`·`README.md`·`.env.example`·`local-dev.md`의 환경변수, `modules/api/notify.md`·`user.md`, `flows.yml`, OpenAPI 스냅샷.

## 8. 다른 레포

**ui 세션**
- 관리자 설정에 "관리자 알림" 구역: 봇 연결·해제, 수단 선택, 종류별 스위치, 받을 수 있는 관리자가 없다는 경고(`noReachableAdmin`). 운영 설정 폼의 저장 버튼과 별개로 바로 저장한다.
- 푸시 자동 등록과 해지를 `pushEnabled` 기준으로 바꾼다.
- 관리자 화면에서도 푸시를 등록하고 화면을 보는 중에 온 푸시를 표시한다.
- 개인정보 처리방침(ui #21)에 관리자 알림이 FCM으로도 간다는 내용을 넣는다. 가입 알림은 회원번호만 싣지만, 매매 오류 알림은 계좌 별칭, 종목, 주문·전략 ID, 증권사 오류 문구를 싣는다. 내용은 지금 텔레그램으로 가는 것과 같다.
- api 배포 확인 뒤에 낸다.

**infra 세션**
- api 배포가 정상으로 확인되고 되돌릴 일이 없어진 뒤, kista-api 환경변수에서 `TELEGRAM_*` 두 개를 지운다. **먼저 지우면 안 된다.** 직전 이미지는 이 값이 없으면 기동하지 않아 되돌리기가 막힌다.
- 새 경로가 web으로 가는지 Caddy 설정을 확인한다.
- infra, GitHub Secrets, fida의 값은 그대로 둔다.

## 9. 배포

- 개발 기준: `premerge/final-with-secret`(64c707e21). 예약된 배포를 모두 합친 대조용 브랜치다. 배포 때는 고유 커밋만 그때의 main으로 옮긴다(#14 패키지 이름 변경 반영).
- 선행: #35·#36(알림 통로 통합), #37·#39(V21·V22), #41(알림 문구).
- 희망 일시: #41 확인 뒤인 2027-02-20(토) 10:17. 등록과 배포는 api-deploy 세션이 한다.
- 배포 전에 등록된 푸시 기기가 있는 활성 관리자가 있는지 읽기로 확인한다. 없으면 ui 배포와 등록까지 앱의 관리자 알림이 아무에게도 가지 않으므로 사용자에게 알리고 진행 여부를 묻는다.
- 순서: api → ui → 관리자가 봇 등록 → infra 환경변수 제거.
- 배포부터 봇 등록까지 관리자 텔레그램은 오지 않는다. 푸시 기기가 등록된 관리자는 푸시로 받는다.

## 10. 검증

- 발송: 종류·수단·역할·상태별 대상, 관리자별·수단별 실패 격리, 조회 실패 때 마지막 목록 사용, 모두 꺼도 오류 로그 저장.
- 설정: 기본값, 봇 연결·해제 때 수단 변화, 봇 없이 텔레그램 선택 거절, 권한 해제·탈퇴 때 행 삭제, `noReachableAdmin`, `pushEnabled`.
- 보안: ADMIN이 아니면 403, 응답과 로그에 토큰 없음, DB에는 암호문.
- 환경변수 없이 컨텍스트가 뜬다. 전체 테스트와 통합 테스트.
