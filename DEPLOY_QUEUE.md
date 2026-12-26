# kista-api 배포 일정

**목적: 각 PC가 자기 PC에서 한 작업을 직접 배포하되, 서로 충돌하지 않게 한다.**

- 마지막 갱신: 2026-12-26 (맥북, #47 등록)
- 운영(origin/main): a454bcf7a
- 모든 PC가 함께 고치는 문서다. 자기 PC가 맡은 배포는 3절에 직접 추가하고 갱신한다.
- 공개 저장소다. 계좌, 전략 ID, 보유 수량, 운영 조회 결과, 고치지 않은 결함의 자세한 내용은 적지 않는다.

읽는 방법: `git fetch origin && git show origin/docs/deploy-queue:DEPLOY_QUEUE.md`

ui 일정: kista-ui 저장소에서 같은 명령을 실행한다.

모든 시각은 KST다. 앞 배포나 관찰이 정상이 아니면 뒤 일정은 멈추거나 밀린다.

## 0. 누가 하는가

- 작업한 PC가 배포한다. 아이맥, 맥북 등 각 PC는 사용자 승인을 받고 3절에 자기 일정을 추가한 뒤 직접 배포한다.
- **3절의 "배포 담당"에 적힌 PC만 그 배포를 한다.** 예정 시각이 지났어도 다른 PC가 대신하지 않고 사용자에게 알린다.
- 담당 칸에는 PC 이름을 적는다(`아이맥`, `맥북` 등). 아이맥의 담당 세션은 api-deploy다.
- 다른 PC가 맡은 줄의 대상, 날짜, 담당은 고치지 않는다. 바꿔야 하면 사용자에게 알린다.
- 사용자가 다른 PC에 배포를 맡기기로 한 작업만 8절에 적는다.

## 1. 규칙

### 일정을 추가할 때

1. 최신 문서를 받아 3절과 5절을 보고, 포함 관계와 충돌 때문에 앞뒤로 가야 하는 배포가 있는지 확인한다.
2. 다른 배포와 시작 시각을 40분 이상 띄운다. 배포 창은 07:00~16:00이다. 11:50~12:05에는 main에 push하지 않는다(12:00에 worker 작업이 돈다).
3. 전 전략의 매매 동작을 바꾸는 배포는 한 미국 세션에 하나만 처음 관찰한다. 전략 종류나 확인할 곳이 달라 원인을 가를 수 있을 때만 다른 매매 변경과 같은 세션에 둔다. 이때도 push는 나눈다.
4. 날짜 순서에 맞는 자리에 줄을 넣는다. 번호는 `8-0`, `8-1`처럼 사이 번호를 쓴다. **이미 있는 번호는 바꾸지 않는다.** ui 일정 문서가 이 번호를 참조한다.
5. 사용자 승인을 받은 뒤에만 넣는다.

### 배포할 때

1. `git fetch origin` 뒤 이 문서를 다시 읽는다. 상태가 `배포 중`인 줄이 있으면 시작하지 않는다.
2. 자기 줄의 상태를 `배포 중`으로 바꿔 이 문서를 push한다. push가 거절되면 다시 받아 1번부터 한다. **이 push가 성공해야 main에 push한다.**
3. 배포할 커밋이 최신 origin/main 위에 있어야 한다(fast-forward). 다른 PC의 배포로 main이 바뀌었으면 main을 다시 합치고 테스트한다. main에 force push하지 않는다.
4. commit status `deploy/production`이 success가 되고, web·worker가 같은 SHA로 정상인지 확인한다. GitHub Actions의 success만으로 끝났다고 판단하지 않는다.
5. 상태를 `완료`로 바꾸고, 맨 위의 운영 SHA와 7절 배포 기록을 고쳐 push한다. 실패하거나 멈췄으면 상태를 `멈춤`으로 바꾸고 이유를 적는다.
6. `배포 중`이 30분 넘게 그대로여도 다른 PC가 풀지 않고 사용자에게 확인한다.

### 브랜치

- 3절에 있는 브랜치에 커밋 추가, rebase, force push, 삭제를 하지 않는다. SHA가 바뀌면 그 배포가 멈춘다.
- 고칠 것을 찾으면 브랜치는 그대로 두고 사용자에게 먼저 보고한다.
- `deploy/*` 브랜치는 만든 PC만 고친다.
- 배포가 끝난 브랜치는 배포한 PC가 지운다. 원격에서 사라졌으면 다시 push하지 않는다.

## 2. 순서를 정하는 기준

1. 다른 브랜치를 품은 브랜치는 품은 것이 먼저 나간 뒤에 배포한다.
2. 매매 동작 변경은 나눠서 배포하고 미국 세션 한 번을 확인한 뒤 다음으로 간다. R7은 두 번 확인한다.
3. 매매와 무관하고 다른 관찰에 영향이 없으면 가장 이른 날에 낸다.
4. 짝 ui가 있으면 api 반영을 확인한 뒤 ui를 낸다.
5. 패키지 이름 변경(R7)은 열린 브랜치를 모두 충돌시키므로, 열린 브랜치를 줄인 뒤에 한다.

## 3. 배포 일정

| # | 일시 | 배포 담당 | 상태 | 대상 브랜치 (SHA) | 순서 근거 |
|---|---|---|---|---|---|
| 1 | 12-23(수) 10:17 | 아이맥 | 완료 | duet/refactor/kbland-weekly-full-index (765111080), duet/fix/kbland-collect-validation (3394ca62d). 슬롯 deploy/1223-kb (7195a2aa2) | 매매와 무관해 먼저 낸다. #9가 앞 브랜치를 품고 있다. |
| 1-1 | 12-23(수) 11:17 | 아이맥 | 완료 | feat/notification-groups의 d61c8e7c3만. 슬롯 deploy/1223-settings (afa870c0f) | #8-0의 선행 커밋이다. |
| 1-2 | 12-23(수) 14:17 | 맥북 | 완료 | fix/list-account-no-masking (71bab31a2). 슬롯 deploy/1223-account-no (83f6aa17e) | 매매와 무관해 가장 이른 빈 시간에 낸다. API 스펙이 바뀐다. 짝 ui(ui #0-1)는 이 배포 뒤에 나간다. |
| 1-3 | 12-24(목) 08:47 | 아이맥 | 완료 | duet/fix/config-properties (101458647). 슬롯 deploy/1224-config (101458647) | 매매 계산·마이그레이션·스펙 변경과 짝 ui가 없어 가장 이른 빈 시간에 낸다. 배치 락과 하트비트를 건드리므로 #5보다 먼저 미국 거래일에 확인한다. |
| 2 | 12-24(목) 10:17 | 아이맥 | 완료 | duet/fix/admin-request-validation (05e6cafab), duet/fix/admin-protection (a161d1623), duet/fix/manual-correction-audit-tx (a32c7f8f5), duet/fix/admin-audit-gaps (9f7112329), duet/fix/privacy-edit-validation (fd5faaafa), duet/refactor/admin-query-simplify (38713e04e). 슬롯 deploy/1224-admin (d31255175, #1-3까지 합침) | 같은 관리자 영역이라 한 번에 검증한다. 표의 순서대로 병합한다. 짝 ui가 있다. |
| 2-1 | 12-24(목) 12:17 | 아이맥 | 완료 | duet/fix/auth-token-lifetime (b2495790a) | #2의 duet/fix/admin-protection을 품고 있어 #2 뒤에 낸다. 보안 보강이라 가장 이른 빈 시간에 낸다. Caddy 설정이 바뀐다. |
| 3 | 12-24(목) 14:17 | 아이맥 | 완료 | fix/vr-sell-last-rung (21e8e37cb) | 03 없이 단독으로 나갈 수 있다. #11이 품고 있다. |
| 3-1 | 12-24(목) 15:17 | 맥북 | 완료 | fix/finance-account-list-no-plain (2cdf233c1). 슬롯 deploy/1224-finance-list (f72773b7e) | #1-2의 후속이다. 짝 ui(ui #0-1)는 12-23에 반영됐고, 그 전에 열린 화면이 정리될 시간을 하루 둔다. 매매와 무관하고 마이그레이션이 없다. API 스펙은 설명만 바뀐다. #4-1이 이 변경 위에서 준비되므로 그 전에 낸다. #1-3~#3과 코드 의존이 없어, 그중 밀린 것이 있어도 `배포 중`인 줄이 없고 운영이 정상이면 낸다. **12-24 15:22 멈춤:** 서버가 이미지를 내려받다가 연결이 끊겨 적용하지 못했다. 코드 문제는 아니다. main은 f72773b7e, 운영은 f6ffae171로 정상이다. **12-25 08:55** 아이맥 #3-2 배포에서 함께 적용됐다. 다시 배포하지 않는다. |
| 3-2 | 12-25(금) 08:47 | 아이맥 | 완료 | duet/fix/public-candles-bounds (46d4f570a), duet/fix/client-error-limits (7cd2a2d21), duet/fix/trade-sse-limits (fd5fe3d98), duet/fix/internal-route-private (cf959480c), duet/fix/client-error-body-cap (2472cd4c2), duet/test/no-live-schedules (9c5f0e1cd) | 공개 경로 보강이다. 매매 계산과 무관하고 마이그레이션과 짝 ui가 없어 가장 이른 빈 시간에 낸다. API 스펙은 설명만 바뀐다. 12-24 배포분과 충돌이 없다. 2472cd4c2에 필요한 kista-infra 정책 변경은 12-24에 운영에 반영됐다. 9c5f0e1cd는 테스트와 문서만 바꾸며, 문서 예산 때문에 #6-0보다 먼저 넣는다. 한 번에 push한다(슬롯 deploy/1225-public). **main에 이미 들어간 #3-1(f72773b7e)도 이 배포에서 함께 적용한다.** #3-1은 따로 다시 적용하지 않는다(12-24 사용자 승인). |
| 4 | 12-25(금) 10:17 | 아이맥 | 완료 | duet/fix/calendar-manual-open-vr-start의 a83b3acc4, 0212fe92c, 436ca162a, a1d497655만 | 03 없이 main에 올라가고, 그날 밤 미국이 휴장이다. |
| 4-1 | 12-25(금) 12:17 | 아이맥 | 완료 | duet/fix/finance-review (67c46bc71), fix/trading-batch-failure-alert (651d3ef93), docs/06-t4-t7-design (9fe265ff9) | 매매와 무관하고 마이그레이션이 없다. #2와 같은 파일을 고쳐 #2 뒤에 낸다. #6-0, #5-1과 한 번에 push한다(슬롯 deploy/1225-finance). API 스펙이 바뀐다(필드 추가). 짝 ui(ui #11)는 이 뒤에 나간다. 651d3ef93은 배치 실패 알림이라 매매 배포 전에 넣는다. 9fe265ff9는 문서뿐이다. |
| 6-0 | 12-25(금) 12:17 | 아이맥 | 완료 | duet/refactor/02-t3-finance-dto (b830a8852). duet/test/07-t4-stats-asserts (27d1e2658)는 #6의 슬롯에 넣는다 | #4-1의 67c46bc71을 품고 있어 같은 push에 넣는다. 가계부 리팩토링이고 마이그레이션, 스펙 변경, 짝 ui가 없다. 테스트 전용 27d1e2658은 #6을 품어 12-26 #6과 함께 낸다. |
| 5-1 | 12-25(금) 12:17 | 아이맥 | 완료 | duet/fix/auth-access-ttl (bf8b5547f) | #2-1을 품고 있다. 짝 ui(ui #8)가 12-23에 먼저 나갔다. #4-1과 한 번에 push한다. |
| 5-2 | 12-25(금) 12:17 | 아이맥 | 완료 | duet/fix/logout-closes-trade-stream (7ebf086d5) | #3-2의 fd5fe3d98과 #5-1을 품고 있다. #4-1, #6-0, #5-1과 한 번에 push한다(슬롯 deploy/1225-finance). 마이그레이션, 스펙 변경, 짝 ui가 없다. |
| 2-2 | 12-25(금) 12:17 | 아이맥 | 완료 | fix/auth-token-followups (89862523e) | #2-1의 후속이다. 카카오 설정 오류를 구분해 보고하고 로그 형식과 문서를 맞춘다. #5-2와 TokenService가 충돌해 같은 슬롯(deploy/1225-finance)에서 풀고 한 번에 push한다. 마이그레이션, 스펙 변경, 짝 ui가 없다. |
| 18 | 12-25(금) 13:17 | 아이맥 | 완료 | duet/feat/fcm-fid (c8dc0e14c) | root V16을 쓴다(새 테이블 추가). firebase-admin 갱신(#17)과 03이 필요하지 않아 앞당겼다. #6-1과 한 번에 push한다(슬롯 deploy/1225-fid). 짝 ui(ui #13)는 이 뒤에 나간다. |
| 6-1 | 12-25(금) 13:17 | 아이맥 | 완료 | fix/vr-rollover-hold-notify (456bc37a1) | trading V30을 쓴다(nullable 컬럼). 03을 품지 않는 알림 수정이라 앞당겼다. #18과 한 번에 push한다. |
| 5 | 12-26(토) 07:23 | 아이맥 | 완료 | deploy/1229-03 (duet/refactor/03-strategy-axis-on-1230 b03695a13, duet/refactor/05-g-finish ba5b352ef 포함) | 03 전략 축 리팩토링이다. 뒤의 브랜치 대부분이 품고 있다. 12-25에 그날의 마지막 main을 합쳐(55b413342) 주문을 비교했고 전 전략이 일치했다. |
| 6 | 12-26(토) 10:17 | 아이맥 | 완료 | duet/fix/stats-performance-review (39acf9919), duet/test/07-t4-stats-asserts (27d1e2658), duet/test/07-t2-strategy-service-test (81d729ee3) | 03을 품고 있다. 조회 쪽 변경이라 미국 세션을 기다리지 않는다. duet/refactor/13-u4-daily-cycle-book을 포함한다. 짝 ui(ui #2)가 있다. 테스트 전용 27d1e2658과 81d729ee3을 함께 넣는다(#8과 한 번에 push한다. 슬롯 deploy/1226-bt 6840d01d6, #5 위에 쌓임). |
| 6-3 | 12-26(토) 10:17 | 아이맥 | 완료 | refactor/01-c-finance-ports (ab4b6c190) | 가계부의 마지막 단일 구현 포트 FinanceMemberPort를 지운다. #6-0 위에 쌓여 있다. #6과 한 번에 push한다(슬롯 deploy/1226-bt). 동작 변경, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋은 9c313e9e5, ab4b6c190이다. |
| 6-4 | 12-26(토) 10:17 | 아이맥 | 완료 | feat/calendar-change-alert (1a3989ddb) | 이미 저장된 오늘 이후 날짜의 휴장 여부나 개장·마감 시각이 바뀌면 관리자에게 알린다. #4 위에 쌓여 있다. #6과 한 번에 push한다(슬롯 deploy/1226-bt). 매매 계산, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋은 b7a42e6ba, 1a3989ddb다. |
| 6-5 | 12-26(토) 10:17 | 아이맥 | 완료 | docs/07-t8-testing-rules (58c5b42ae) | 테스트를 어디에 쓸지 정한 문서다. 문서 3개만 바뀐다. #6-4 위에 쌓여 있어 #6과 한 번에 push한다(슬롯 deploy/1226-bt). 고유 커밋은 58c5b42ae 하나다. |
| 8 | 12-26(토) 10:17 | 아이맥 | 완료 | duet/fix/backtest-findings (8f1655c26), duet/refactor/backtest-query-object (924dcb325) | 03을 품고 있다. 주문 계산을 바꾸지 않는다. duet/refactor/backtest-engine-tidy를 포함한다. 짝 ui(ui #4, #4-1, #5)가 있다. 슬롯 deploy/1226-bt (6840d01d6, #6 포함). #6 묶음과 한 번에 push한다. |
| 19 | 12-26(토) 13:47 | 아이맥 | 완료 | duet/refactor/13-u7-runtime-settings (a0a00324d) | root V17을 쓴다. **V16(#18)이 먼저 적용돼야 한다.** #2를 품고 있고, 03 비교 슬롯에 충돌을 넣지 않으려고 #5 뒤에 낸다. 스펙은 타입 이름만 바뀐다. **배포 때부터 12-29 아침 관찰이 끝날 때까지 관리자 설정을 저장하지 않는다.** 슬롯 deploy/1226-settings (a454bcf7a, #8 위에 쌓임). |
| 14-0 | 12-27(일) 08:47 | 맥북 | 예정 | feat/orders-has-fill (c68e92070) | 전략 주문 내역 조회에 체결 수량이 있는 주문만 거르는 선택 파라미터 hasFill을 추가한다. 조회만 바뀌고 매매 계산, 주문, 마이그레이션 변경이 없다. API 스펙 변경 있음(추가만). 짝 ui는 kista-ui fix/order-history-partial-fill이고 **이 api가 먼저 나가야 한다.** #16 뒤에는 하루 이상 배포를 비우므로 그 앞에 단독으로 낸다. 고유 커밋 c68e92070. 슬롯 deploy/1227-orders (4545970cc, #19 슬롯 a454bcf7a 위에 쌓임). |
| 14-1 | 12-27(일) 10:17 | 아이맥 | 예정 | duet/fix/secret-storage (0b91076e9, 슬롯 deploy/1227-secret b16b7389d, #14-0 슬롯 4545970cc 위에 #14-1~#14-4를 쌓음) | 비밀값 보관 보강. 매매와 무관하고 마이그레이션, 스펙 변경, 짝 ui가 없다. R7 뒤보다 앞이 충돌이 적다. #14-2, #14-3, #14-4와 한 번에 push한다. 12-26 준비 완료: 전체 test·integration, 문서 예산, 별도 검수 통과. **#14-0(08:47)이 나간 뒤에 낸다.** |
| 14-2 | 12-27(일) 10:17 | 아이맥 | 예정 | refactor/02-t7-stats-views (15d19c20e) | 통계·백테스트 응답의 중복 사본 코드를 정리한다. 응답 형식은 그대로다. #14-1과 한 번에 push한다(슬롯 deploy/1227-secret). **#6, #8이 운영에 나간 뒤에만 낸다.** #6이나 #8이 밀리거나 합친 테스트에 문제가 있으면 이 브랜치만 뺀다. 매매 동작, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 하나. |
| 14-3 | 12-27(일) 10:17 | 아이맥 | 예정 | refactor/02-t4-admin-views (e814afa0c) | 관리자·벤치마크·계좌 응답과 요청의 중복 사본 코드를 정리한다. JSON 형식과 검증 메시지는 그대로다. #14-1, #14-2와 한 번에 push한다(슬롯 deploy/1227-secret). 합친 테스트나 검토에서 문제가 있으면 이 브랜치만 뺀다. 빼더라도 #14(R7) 전에 낸다. 매매 동작, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 하나. |
| 14-4 | 12-27(일) 10:17 | 아이맥 | 예정 | refactor/02-trading-response-copies (162545ce7) | 전략 검증, 최소 투자금 미리보기, 원장 합산, 주문 취소 결과, 다음 주문 미리보기 응답의 중복 사본 코드를 정리한다. JSON 형식은 그대로다. #14-1, #14-2, #14-3과 한 번에 push한다(슬롯 deploy/1227-secret). 합친 테스트나 검토에서 문제가 있으면 이 브랜치만 뺀다. 빼더라도 #14(R7) 전에 낸다. 주문 계산과 접수, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 하나. |
| 16-1 | 12-27(일) 12:17 | 아이맥 | 예정 | duet/chore/drop-legacy-tables (17e837d8f) | 쓰지 않는 테이블 2개를 지운다(root V18, trading V31). **V16(#18), V17(#19), V30(#6-1)이 운영에 적용된 뒤에만 낸다.** 먼저 나가면 그 번호를 실은 이미지가 기동하지 못한다. 셋 중 하나라도 밀리면 이것도 미룬다. 필요한 kista-infra 변경은 12-24에 반영됐다(7624303). 매매 계산과 무관하고 스펙 변경과 짝 ui가 없다. 지운 테이블은 되돌릴 수 없지만 직전 이미지도 쓰지 않아 이미지 롤백은 된다. #16 뒤에 하루를 비우려고 #16보다 먼저 낸다. 슬롯 deploy/1227-drop (14dafb01a, #14-1 슬롯 b16b7389d 위에 쌓임). 12-26 준비 완료: 전체 test·integration, 문서 예산, 마이그레이션 검사, 별도 검수 통과. 매시 정각 백업과 겹치지 않게 낸다. |
| 16 | 12-27(일) 13:47 | 아이맥 | 예정 | duet/chore/actions-minor-patch (1aad158f6) | 배포 워크플로가 바뀌므로 다음 배포까지 하루 이상 남는 날 낸다. #16-1이 정상일 때 낸다. 다음 실제 배포는 12-28 14:17 #16-2다. 앱은 재배포되지 않는다. push 뒤 build_only 수동 실행으로 GHCR 로그인을 확인한다. |
| 16-2 | 12-28(월) 14:17 | 맥북 | 예정 | fix/toss-failure-classification (fda6c78ab) | 토스 인증 실패와 일시 장애를 구분하고, 재요청의 거절 판정을 좁힌다. 지원하지 않는 요청·응답 형식은 415·406으로 응답한다. 주문 계산은 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. 매매에 닿는 곳은 토스 경로뿐이라 #5의 첫 세션과 원인을 가를 수 있다. #16-1과 #16이 모두 정상일 때만 낸다. #16 뒤 첫 앱 배포라 배포 잡의 토큰 발급과 서버 적용 요청도 확인한다. 고유 커밋 dd6fcc02c, fda6c78ab. 슬롯 deploy/1228-toss. |
| 16-4 | 12-28(월) 14:17 | 맥북 | 예정 | docs/rollback-runbook (a12b2d4ce) | 되돌리기 절차와 배포 금지 창(매일 07:25~07:40 KST) 문서를 지금 kista-infra 동작에 맞춘다. 문서 두 개(deploy/server/README.md, docs/agents/docker-infra.md)만 바뀐다. 따로 내지 않고 #16-2와 한 번에 push한다. #16-2가 밀리면 다음 맥북 배포에 싣는다. 고유 커밋 a12b2d4ce. |
| 16-5 | 12-28(월) 14:17 | 맥북 | 예정 | chore/integration-db-name (6046d6f93) | integration 태스크도 `-Dkista.test-db-name`으로 테스트 DB를 바꿀 수 있게 한다. 지정하지 않으면 전과 같이 kistadb_it를 쓴다. build.gradle.kts의 테스트 태스크 한 줄과 docs/agents/local-dev.md만 바뀌고 앱 코드, 매매 동작, 마이그레이션, 스펙 변경, 짝 ui가 없다. 따로 내지 않고 #16-2, #16-4와 한 번에 push한다(슬롯 deploy/1228-toss). #16-2가 밀리면 다음 맥북 배포에 싣는다. 고유 커밋 6046d6f93. |
| 16-3 | 12-28(월) 15:17 | 아이맥 | 예정 | fix/finance-yearly-full-year (6fc57573d) | 가계부의 올해 연간 집계(요약, 추이, 예산 대비 실적)를 오늘까지에서 12월 31일까지로 넓힌다. 올해 예산 배정액은 12개월치, 월평균은 이번 달 말일까지로 계산한다. 응답에 comparableTotal을 추가한다(API 스펙 변경). 매매 코드와 마이그레이션은 바뀌지 않는다. #16-2가 끝난 뒤에 낸다. **짝 ui(kista-ui feat/finance-yearly-full-year)를 바로 이어서 낸다. 그날 14:50까지 짝 ui가 준비되지 않으면 이 배포도 함께 미룬다.** 되돌릴 때는 api를 먼저, ui를 바로 이어서 되돌린다. ui만 되돌리지 않는다. 고유 커밋 cefc282de, 6fc57573d. 슬롯 deploy/1228-finance. |
| 7-1 | 12-29(화) 08:47 | 아이맥 | 예정 | fix/notify-delivery (c3c1b5ca2) | 03 첫 미국 세션(12-28 밤)은 기존 알림 방식으로 관찰한다. #9, #10과 충돌하므로 그 앞에 넣는다. #8-0과 한 번에 push한다(슬롯 deploy/1229-notify). |
| 8-0 | 12-29(화) 08:47 | 아이맥 | 예정 | feat/notification-groups의 5f2f5b232 (설계 문서 6feb185c6 포함) | #7-1 위에 쌓여 있어 같은 push에 넣는다. 짝 ui(ui #6)가 있다. |
| 7-2 | 12-29(화) 08:47 | 아이맥 | 예정 | duet/fix/revoke-clears-push (5eb425d7a) | #5-2와 #18을 품고 있고 #7-1의 재시도가 필요하다. #7-1, #8-0과 한 번에 push한다(슬롯 deploy/1229-notify). 스펙 변경과 짝 ui가 없다. |
| 7-3 | 12-29(화) 08:47 | 아이맥 | 예정 | fix/client-error-limit-alert (2a9cd54d2) | 화면 오류 리포트가 하루 한도에 도달하면 관리자에게 한 번 알린다. #7-1, #8-0, #7-2와 한 번에 push한다(슬롯 deploy/1229-notify). 매매 동작, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 하나. |
| 7 | 12-29(화) 10:17 | 아이맥 | 예정 | duet/fix/calendar-manual-open-vr-start의 e890c2b72, 704d89dbc | 03의 VrKind가 필요하다. 살아 있는 VR 주문이 전후로 같을 때만 낸다. 짝 ui(ui #3)가 있다. |
| 8-1 | 12-29(화) 14:17 | 아이맥 | 예정 | duet/fix/market-data-checks (7bb0497ac), duet/fix/meritz-price-per-ticker의 296452042만 | 03 첫 세션을 확인한 뒤 낸다. duet/fix/price-missing-skip, duet/fix/price-fetch-retry, duet/fix/unreported-day-guard를 포함한다. #9, #11, #12, #13이 품고 있고 #15의 전제다. 슬롯 deploy/1229-price. |
| 9 | 12-30(수) 10:17 | 아이맥 | 예정 | fix/infinite-recap-correction-only (484444825) | 매매 수정 통합본이다. #8-1 첫 세션을 확인한 뒤 낸다. **#11, #12, #13이 이 브랜치의 커밋 대부분(a03a6e37f까지)을 품으므로 이것이 밀리면 셋도 밀린다.** 짝 ui(ui #7의 eb749cfa)가 있다. |
| 8-2 | 12-30(수) 14:17 | 아이맥 | 예정 | duet/fix/fear-greed-live-input (2cb001117) | 03을 품고 있고 #12가 이것을 품고 있다. #11과 한 번에 push한다(슬롯 deploy/1230-fgvr). |
| 11 | 12-30(수) 14:17 | 아이맥 | 예정 | refactor/vr-build-orders-two-rules (a67360aef) | #3, #8-1과 #9의 커밋 대부분을 품어 #9 뒤에 낸다. 주문 결과가 바뀌지 않는 정리다. |
| 11-1 | 12-30(수) 14:17 | 아이맥 | 예정 | refactor/01-c-runtime-settings-store (4177b623e) | 구현이 하나뿐인 RuntimeSettingsPort를 지운다. #19 위에 쌓여 있어 #19 관찰(12-29 아침) 뒤에 낸다. #8-2, #11과 한 번에 push한다(슬롯 deploy/1230-fgvr). 동작 변경, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋은 4177b623e 하나다. |
| 12 | 12-31(목) 10:17 | 아이맥 | 예정 | fix/dca-review (f910ddaa5) | #8-2와 #9의 커밋 대부분을 품고 있다. #9 첫 세션을 확인한 뒤 낸다. |
| 13 | 12-31(목) 14:17 | 아이맥 | 예정 | fix/manual-run-lock-alert (266ce855f, fix/price-failure-followups 2d99275bc와 fix/ledger-report-completeness cad2af093 포함) | #12 위에 있다. 따로 되돌릴 수 있게 #12와 나눠 push한다. 준비가 늦으면 1-5 10:17로 옮기고 #15는 1-6 10:17로 미룬다. 슬롯에서 #15-11(dedf58e0a)의 decisions.md 문장을 미리 넣는다. |
| 13-1 | 1-1(금) 10:17 | 맥북 | 예정 | fix/vr-reconfigure-race (5703dd3df) | VR 재설정을 투자금 추가·인출과 같은 사이클 잠금으로 처리한다. 주문 계산식은 바뀌지 않지만 공용 사이클 잠금을 고치므로 매매 경로 변경으로 보고 단독으로 낸다. #13 첫 세션 확인(1-1 아침)이 정상일 때만 낸다. #13이 밀리면 함께 미루고 날짜를 다시 정하되 R7(#14) 전에 낸다. 1-1은 미국 휴장이라 첫 세션은 1-4 밤이고, #10과 같은 세션에 처음 관찰된다. 1-5 아침에 VR 롤오버, 투자금 조정, 주문 재보정을 따로 확인해 원인을 가른다. 마이그레이션, 스펙 변경, 짝 ui가 없고 직전 이미지로 되돌릴 수 있다. 고유 커밋 5703dd3df. 슬롯 deploy/0101-vr-lock. #10과 #17 슬롯은 이 배포 뒤의 main에 맞춘다. |
| 10 | 1-2(토) 10:17 | 아이맥 | 예정 | duet/chore/boot-4.2.0 (b90f7c59a) | 프레임워크 변경이라 단독으로, 미국 장이 없는 주말에 낸다. |
| 17 | 1-2(토) 14:17 | 아이맥 | 예정 | duet/chore/springdoc-3.3.0 (13f893b4e, duet/chore/deps-after-boot-4.2 290c6dc6b 포함) | #10을 품고 있다. 따로 되돌릴 수 있게 #10과 나눠 push한다. 슬롯 deploy/0102-deps. |
| 15 | 1-5(화) 10:17 | 아이맥 | 예정 | duet/fix/privacy-review-followups (cf7906505, duet/fix/privacy-valuation-and-budget 73292ba69 포함) | #8-1과 #13 뒤에 낸다. Boot 첫 세션(1-4)을 확인한 뒤 낸다. R7 전에 내면 이름을 맞출 일이 없다. cf7906505는 백테스트와 모의계좌의 체결 판정만 바꾼다. 슬롯 deploy/0105-privacy. |
| 12-1 | 1-5(화) 13:17 | 아이맥 | 예정 | refactor/r7-prep-on-1229-03 (a99e60e6f) | R7 준비 커밋이다. 이름 변경과 분리해 먼저 관찰한다. 슬롯 deploy/0105-r7prep. |
| 15-2 | 1-6(수) 10:17 | 아이맥 | 예정 | fix/rerun-sell-after-partial-cancel (104e549e5) | 매도 수량 판정 보강이다. 매매 변경이라 #15 첫 세션을 확인한 뒤 따로 낸다. 기준이 #13(266ce855f)이라 #13 뒤에만 나간다. 마이그레이션, 스펙 변경, 짝 ui가 없다. 1-6에 #15가 밀려 오면 날짜를 다시 정한다. 슬롯 deploy/0106-sell. |
| 15-6 | 1-6(수) 12:17 | 맥북 | 예정 | fix/account-input-guards (89bf8bcfb) | 토스 계좌를 등록할 때 계좌번호를 대조하고, 자릿수가 지나치게 큰 소수 입력을 400으로 거절한다. 공용 JSON 설정을 바꾸므로 #10의 첫 미국 세션(1-5 아침)을 확인한 뒤 낸다. #16-2 위에 쌓여 있어 그 뒤에만 나가고, 같은 날 #15-2가 정상일 때만 낸다. 앞 일정이 밀리면 양보하고 날짜를 다시 정한다. 주문 계산, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 aac13b969, 89bf8bcfb. 슬롯 deploy/0106-guards. 1-7 아침에 확인한다. |
| 15-7 | 1-6(수) 12:17 | 맥북 | 예정 | fix/toss-key-account-check (19f057604) | 토스 키를 바꿀 때 계좌번호까지 대조한다. #15-6 바로 위에 쌓여 있어 한 번에 push한다(슬롯 deploy/0106-guards). 매매 배치와 무관하고 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 19f057604. |
| 15-8 | 1-6(수) 12:17 | 맥북 | 예정 | fix/meritz-fill-direction (5807a8e52) | 메리츠 체결 내역의 매도매수구분이 알려진 값이 아니면 조회 실패로 처리한다. 사전 확인을 12-26에 마쳤다. #15-6, #15-7, #15-9, #15-10과 한 번에 push한다(슬롯 deploy/0106-guards). 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 5807a8e52. 1-7 아침에 마감 정산을 확인한다. |
| 15-9 | 1-6(수) 12:17 | 맥북 | 예정 | fix/report-after-save-failure (abda13e35) | 원장 저장 뒤 사이클 재등록이나 VR 롤오버가 실패해도 매매 리포트를 보낸다. 기준이 #13(266ce855f)이라 #13 뒤에만 나간다. #15-6, #15-7과 한 번에 push한다(슬롯 deploy/0106-guards). 주문 계산과 원장 저장은 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 abda13e35. 1-7 아침에 확인한다. |
| 15-10 | 1-6(수) 12:17 | 맥북 | 예정 | fix/order-edge-guards (589be21e8) | 주문 정리와 입력 검증의 예외 상황을 보강하고, 매일 09:30 KST 미접수 주문 정리 작업을 worker에 추가한다. 기준이 #13(266ce855f)이라 #13 뒤에만 나가고, 토스 오류 분류를 바꾸는 #16-2 뒤에 낸다. #15-6, #15-7, #15-9와 한 번에 push한다(슬롯 deploy/0106-guards). 주문 계산, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 bda07ae1f, 589be21e8. 1-7 아침과 09:30 첫 정리 실행 뒤에 확인한다. |
| 15-11 | 1-6(수) 12:17 | 맥북 | 예정 | docs/fee-decision-rate-only (dedf58e0a) | decisions.md의 수수료 항목 첫 문장만 고친다. 그 항목이 #13에 들어 있어 #13 뒤에만 나간다. #15-6~#15-10과 한 번에 push한다(슬롯 deploy/0106-guards). 코드는 바뀌지 않는다. 브랜치는 #38-2 위에 있지만 첫 문장만 옮기므로 먼저 나가도 된다. |
| 15-3 | 1-7(목) 10:17 | 아이맥 | 예정 | duet/feat/ops-metrics (b7aca5255) | 운영 지표 추가. 주문 접수와 증권사 호출 코드에 집계를 더하므로 단독으로 내고 1-8 아침에 확인한다. R7 전에 내면 이름을 옮길 일이 없다. 앞 배포가 밀려 이날을 써야 하면 1-13(수) 10:17로 옮긴다. 마이그레이션, 스펙 변경, 짝 ui가 없다. 슬롯 deploy/0107-metrics. |
| 15-4 | 1-7(목) 12:17 | 아이맥 | 예정 | fix/preview-dropped-sells (621038522) | 배치가 내지 않을 매도를 다음 주문 미리보기가 경고로 알린다. 주문 계산과 접수는 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. #15-2 위에 쌓여 있어 그 뒤에만 나간다. #15-3이 정상으로 끝난 뒤 따로 내고, #15-3이 1-13으로 밀리면 함께 밀린다. 고유 커밋 621038522만 옮긴다. 슬롯 deploy/0107-preview는 1-6 13:17에 만들고 1-8 아침에 확인한다. |
| 15-5 | 1-8(금) 10:17 | 맥북 | 예정 | fix/pause-during-planning (07755e774) | 계획 주문을 저장하기 직전에 전략 상태를 다시 확인한다. 모든 전략의 주문 저장 경로라 단독으로 내고 첫 미국 세션을 1-9 아침에 확인한다. **#14는 이 확인이 정상일 때 낸다. #14 브랜치는 이 배포가 끝난 뒤의 main에서 만든다.** 기준이 #13(266ce855f)이라 #13 뒤에만 나가고, #15-3과 #15-4의 1-8 아침 확인이 정상일 때만 낸다. 앞 일정이 밀려 1-8을 예비일로 써야 하면 이 배포가 양보하고 날짜를 다시 정한다. 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 07755e774 하나. 슬롯 deploy/0108-pause. |
| 14 | 1-9(토) 10:17 | 아이맥 | 예정 | R7 패키지 루트 이름 변경 (브랜치 없음, 1-8에 main에서 생성) | 열린 브랜치를 모두 충돌시키므로 위 배포가 끝난 뒤 주말에 단독으로 내고 2거래일(1-12, 1-13 아침) 관찰한다. 밀린 배포를 위한 예비일은 1-7과 1-8이고, 1-7을 쓰게 되면 #15-3을 1-13으로 옮긴다. #20~#24는 이 관찰이 끝난 뒤 새 이름으로 옮겨 낸다. |
| 20 | 1-14(목) 10:17 | 아이맥 | 예정 | refactor/06-t4-batch-scheduler (64c46a250) | 매매 스케줄러 3개를 하나로 합친다. R7 관찰(1-13)이 끝난 뒤 내고 2거래일(1-15, 1-16 아침) 관찰한다. R7 뒤 고유 커밋만 새 패키지 이름으로 옮긴다. |
| 21 | 1-16(토) 10:17 | 아이맥 | 예정 | refactor/14-t7-single-price-fetch (ce962c457) | 접수 직전 현재가 재조회를 지운다. #20 위에 쌓여 있다. 배포 전에 계획부터 접수까지의 간격을 확인하고, 1분을 넘는 날이 있으면 내지 않는다. 1-18은 미국 휴장이라 1-20 아침에 확인한다. |
| 22 | 1-16(토) 12:17 | 아이맥 | 예정 | feat/admin-manual-run-response (6036a4f4b) | 수동 실행이 접수 여부와 거절 사유를 응답한다. #2가 먼저 나가야 하고 #21 위에 쌓여 있다. 매매 계산과 무관하다. API 스펙이 바뀐다(202 외에 200 응답 추가). 짝 ui는 만들지 않는다(12-26 사용자 결정). 이 경로를 부르는 화면이 없어 단독으로 낸다. |
| 23 | 1-20(수) 10:17 | 아이맥 | 예정 | refactor/06-t5-session-time-model (0af096e41) | 고정 시각표를 지우고 실제 장 시간으로 판정한다. #21 첫 세션을 확인한 뒤 낸다. 메타의 marketSessions 필드를 지우므로 ui가 쓰지 않는 것을 먼저 확인한다. 1-21 아침에 확인한다. |
| 24 | 1-21(목) 10:17 | 아이맥 | 예정 | refactor/06-t7-cleanup (563e69fa0) | 배치 락을 끝나면 바로 풀고 하트비트를 하루 한 번으로 줄인다. 새 외부 감시 체크와 kista-infra 설정이 준비된 뒤에만 낸다. 07:30~07:40에는 배포하지 않는다. 1-22 아침에 확인한다. |
| 24-1 | 1-22(금) 10:17 | 맥북 | 예정 | fix/order-skip-alerts (d45e8b641) | 내지 못한 주문을 사용자와 관리자에게 알리고, 정지·삭제된 전략의 주문은 다시 요청하지 않는다. 배치 경로라 #20~#24와 같은 세션에 두지 않고 #24 확인(1-22 아침) 뒤 단독으로 낸다. #15-5 위에 쌓여 있다. 앞 일정이 밀리면 양보하고 날짜를 다시 정한다. 주문 계산, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 d45e8b641만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0122-alerts. 1-23 아침에 확인한다. |
| 25 | 1-23(토) 10:17 | 아이맥 | 예정 | duet/feat/data-retention-jobs (db8530604), duet/feat/withdrawn-user-purge (bb8842cfa) | 오래된 운영 기록과 탈퇴 30일이 지난 개인정보를 매일 새벽에 정리한다. 매매 계산과 무관하고 마이그레이션, 스펙 변경, 짝 ui가 없다. #24 위에 쌓여 있어 #24 확인(1-22 아침) 뒤에 낸다. R7 뒤 고유 커밋 db8530604, 4baa07225, bb8842cfa만 새 패키지 이름으로 옮긴다. 1-24 아침에 첫 정리 결과를 확인한다. |
| 26 | 1-24(일) 10:17 | 아이맥 | 예정 | refactor/03-t6-strategy-detail (44ec65917) | 전략 상세를 배치 조회로 조립하고 조회 응답 사본을 지운다. 매매 계산과 원장 저장은 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. #25 위에 쌓여 있어 첫 정리 확인(1-24 아침) 뒤에 낸다. 고유 커밋 44ec65917만 새 패키지 이름으로 옮긴다. 1-26 아침에 확인한다. |
| 27 | 1-26(화) 10:17 | 아이맥 | 예정 | refactor/02-t6-trading-store (c10c6741b) | 매매 저장 어댑터를 Store 7개로 합친다. 주문·원장 저장 경로 전체라 단독으로 낸다. #26 위에 쌓여 있어 #26 확인 뒤에 낸다. 마이그레이션과 스펙 변경이 없다. 고유 커밋 10d32f06c, c10c6741b만 옮긴다. 앞 순번이 지워진 포트를 쓰면 Store로 바꾼다. 1-27 아침에 확인한다. |
| 27-3 | 1-27(수) 10:17 | 맥북 | 예정 | fix/session-token-guards (bea2b6f5e) | 로그인 세션 교체와 증권사 토큰 저장, 모의계좌 등록을 보강한다. #15-7 위에 쌓여 있어 그 뒤에만 나간다. 메리츠 토큰 저장 형식이 바뀌므로 #27 확인(1-27 아침) 뒤 단독으로 낸다. **이 배포보다 앞선 이미지로 되돌리면 저장된 메리츠 토큰을 비워야 한다. 절차는 이 브랜치의 deploy/server/README.md에 있고, 실행 전에 사용자에게 승인받는다.** 앞 일정이 밀리면 양보하고 날짜를 다시 정한다. 주문 계산과 마이그레이션이 없고 API 스펙은 설명만 바뀐다. 짝 ui는 kista-ui fix/login-forward-session-cookie이고 ui가 먼저 나가는 편이 낫다. 고유 커밋 bea2b6f5e만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0127-session. 1-28 아침에 확인하고, #27-1은 이 확인이 정상일 때 낸다. |
| 27-1 | 1-28(목) 10:17 | 맥북 | 예정 | feat/withdrawal-privacy-gaps (14f1bb0e6) | #25의 후속으로 개인정보 정리를 보강한다. 매매 계산과 무관하고 마이그레이션, 스펙 변경, 짝 ui가 없다. web·worker가 모두 재기동된다. #25 위에 쌓여 있어 첫 정리 확인(1-24 아침) 뒤에만 내고, #27 확인(1-27 아침) 뒤 비는 날에 단독으로 낸다. 고유 커밋 14f1bb0e6만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0128-privacy. 1-29 아침에 확인한다. |
| 27-2 | 1-29(금) 10:17 | 맥북 | 예정 | fix/vr-resume-rollover (753bc62ca) | 롤오버일이 여러 번 지난 VR 전략은 가장 최근 롤오버일로 한 번에 넘기고 적립·인출을 1회만 반영한다. 제때 롤오버되는 전략은 결과가 같다. 매매 변경이라 #27-1 확인(1-29 아침) 뒤 단독으로 낸다. 앞 일정이 밀리면 양보하고 날짜를 다시 정한다. 마이그레이션과 짝 ui가 없고 API 스펙은 설명만 바뀐다. 고유 커밋 753bc62ca만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0129-vr. 1-30 아침에 확인하고, #28은 이 확인이 정상일 때 낸다. |
| 27-4 | 1-30(토) 10:17 | 맥북 | 예정 | fix/user-facing-guards (5245b8971) | 알림, 계좌, 설정의 경계 상황 처리를 보강한다. 매매 주문과 원장 계산은 바뀌지 않는다. #27-3 위에 쌓여 있어 그 뒤에만 나가고, #27-2 확인(1-30 아침) 뒤에 낸다. 중단된 이벤트의 재발행 설정(staleness)을 더하므로 #7-1의 registry-trigger-annotation이 운영에 있어야 한다. 배포 직전에 public.event_publication의 미완료 행이 0인지 확인한다. 앞 일정이 밀리면 양보하고 날짜를 다시 정한다. 마이그레이션이 없고 API 스펙은 일괄 등록 미리보기 응답에 필드 하나가 추가된다. 짝 ui는 ui #31(순서 무관)과 ui #35(**이 api가 먼저**)이고 같은 날 10:45 목표다. 이 줄이 밀리면 ui 담당에게 알린다. 고유 커밋 5245b8971만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0130-guards. 1-31에 확인하고, 2-1 13:17 #28 슬롯보다 먼저 끝낸다. |
| 27-5 | 1-30(토) 10:17 | 맥북 | 예정 | fix/daily-trades-exclude-mock (4313d96d7) | 대시보드 일별 거래 합계에서 모의계좌 체결을 뺀다. 주문, 원장, 마이그레이션은 바뀌지 않고 API 스펙은 설명만 바뀐다. #27-4와 한 번에 push한다(슬롯 deploy/0130-guards). **짝 ui(kista-ui fix/dashboard-calendar-exclude-mock)가 먼저 배포됐거나 같은 날 배포가 확정된 경우에만 낸다. 아니면 이 줄만 뺀다.** 브랜치는 #38-1 위에 있지만 그 코드에 기대지 않아 #27 뒤면 나갈 수 있다. 고유 커밋 4313d96d7만 새 패키지 이름으로 옮긴다. |
| 27-6 | 1-30(토) 10:17 | 맥북 | 예정 | fix/admin-band-width-limit (247bd7d85) | 관리자 매매 정책에서 VR 밴드 폭 100 이상을 저장하지 못하게 한다. 이미 저장된 설정의 조회와 기동, 매매 계산은 바뀌지 않는다. 마이그레이션이 없고 API 스펙은 설명 한 줄만 바뀐다. #19와 #15-10이 모두 나간 뒤에만 낸다. #27-4와 한 번에 push한다(슬롯 deploy/0130-guards). 고유 커밋 247bd7d85만 새 패키지 이름으로 옮긴다. |
| 28 | 2-2(화) 10:17 | 아이맥 | 예정 | refactor/11-t7-fold-detail-tables (a90b45acf) | 전략 상세 테이블 4개를 부모 컬럼으로 옮기는 1단계다(trading V32). **V30(#6-1), V31(#16-1)이 적용된 뒤에만 낸다.** #27 위에 쌓여 있고 고유 커밋 e3c2ecda1, a90b45acf만 옮긴다. 주문·원장 경로라 단독이다. 스펙 변경과 짝 ui가 없다. **직전 이미지로 되돌리면 그대로 재배포하지 않는다. 백필을 새 마이그레이션으로 먼저 넣을 때까지 모든 PC가 kista-api push를 멈춘다.** 옛 이미지는 옛 상세 테이블에만 쓰고 V32 백필은 다시 돌지 않기 때문이다. 백필이 trading V33을 쓰면 #39의 trading V33을 다음 번호로 미루고, 백필을 #39보다 먼저 낸다. 재배포는 kista-infra의 배포 전 검사가 막으므로(자동 롤백 뒤에도 같다) push로 이미지를 만든 뒤 미완료 EPR을 확인하고, 사용자가 Reconcile App을 그 SHA와 force=true로 직접 실행한다. 2-3, 2-4 아침에 확인한다. 옛 테이블 삭제는 따로 낸다. |
| 29 | 2-5(금) 10:17 | 아이맥 | 예정 | refactor/01-c-remaining-ports (dc540dc45), test/07-t5-t7-tests (b96b78997) | 구현이 하나뿐인 포트 19개를 지운다. 매매 계산과 주문은 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. #28 위에 쌓여 있어 #28 관찰(2-4 아침) 뒤에 낸다. 고유 커밋 da057683a, dc540dc45만 옮긴다. 앞 배포가 옛 포트 이름을 쓰므로 슬롯에서 이름을 맞춘다. 2-6 아침에 확인한다. b96b78997은 테스트와 문서만 바꾼다. 충돌이 크면 이것만 뺀다. |
| 29-1 | 2-5(금) 10:17 | 아이맥 | 예정 | refactor/01-c-token-coordinator (389441ef7) | 구현이 하나뿐인 TokenCoordinator를 지운다. #29 위에 쌓여 있어 한 번에 push한다. 동작 변경, 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 389441ef7만 새 패키지 이름으로 옮긴다. 배포 뒤 증권사 토큰 발급 오류와 401을 함께 본다. |
| 29-2 | 2-5(금) 10:17 | 아이맥 | 예정 | docs/13-u5-notify-design (d0a2dda88) | 알림 정리 설계 문서다. 문서 3개만 바뀐다. #29-1 위에 쌓여 있어 한 번에 push한다. 고유 커밋 2ae805e12, d0a2dda88만 옮긴다. |
| 30 | 2-6(토) 10:17 | 맥북 | 예정 | feat/stop-collecting-email (d6e9c771d) | 회원 이메일을 더는 받거나 저장하지 않는다. 매매 계산과 무관하고 마이그레이션, 스펙 변경, 짝 ui가 없다. web·worker가 모두 재기동된다. #27-1 위에 쌓여 있고, #29 확인(2-6 아침) 뒤에만 낸다. 고유 커밋 d6e9c771d만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0206-email. 2-7 아침에 확인한다. |
| 31 | 2-7(일) 10:17 | 맥북 | 예정 | chore/drop-users-email (1ec527781) | 저장된 회원 이메일을 지우고 users.email 열을 없앤다(root V19). **#30 이미지가 web·worker 모두에 떠 있고 V16(#18), V17(#19), V18(#16-1)이 적용된 뒤에만 낸다.** #30이 밀리거나 되돌려지면 이것도 미룬다. **되돌릴 수 없고, 적용한 뒤에는 #30보다 앞선 이미지로 롤백할 수 없다.** 사용자가 12-26에 맥북 api 배포를 모두 사전 승인했다. 위 조건이 하나라도 맞지 않으면 내지 않고 묻는다. 스펙 변경과 짝 ui가 없다. 고유 커밋 1ec527781만 옮긴다. 슬롯 deploy/0207-email. 배포 뒤 할 일(users VACUUM)도 승인받고 한다. |
| 32 | 2-8(월) 10:17 | 아이맥 | 예정 | fix/13-u5-notify-wording (cff9774f5) | 매매 알림의 금액·전략 표기와 제목을 통일하고 관리자용·사용자용 이벤트를 나눈다. 알림 문구가 바뀌므로 #29 묶음과 섞지 않고 단독으로 낸다. #29-2 위에 쌓여 있어 #29 확인(2-6 아침) 뒤에만 낸다. 주문 판정은 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 cff9774f5만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0208-wording은 2-7 13:17에 만든다. 2-9 아침에 확인한다. |
| 33 | 2-9(화) 10:17 | 아이맥 | 예정 | feat/session-absolute-expiry (5d1d8bc41) | 로그인 유지를 최대 90일로 제한한다. refresh_tokens에 열을 추가한다(root V20). **root V16~V19가 모두 적용된 뒤(#31 뒤)에만 낸다. #31이 밀리면 이것도 미룬다.** #32 확인(2-9 아침) 뒤 단독으로 낸다. 매매와 무관하고 스펙 변경과 짝 ui가 없다. 열에 기본값이 있어 이미지만 되돌려도 된다. 고유 커밋 5d1d8bc41만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0209-session은 2-8 13:17에 만든다. 2-10 아침에 확인한다. |
| 34 | 2-10(수) 10:17 | 아이맥 | 예정 | fix/dca-reject-record-isolation (db6f38ea5) | 증권사가 거절한 DCA 주문을 건마다 따로 기록하고, 기록하지 못한 건수를 사용자에게 알린다. #32 위에 쌓여 있고 #33 확인(2-10 아침) 뒤에 낸다. 주문 접수 클래스를 고치므로 단독으로 낸다. 접수 조건과 원장은 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 db6f38ea5만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0210-dca는 2-9 13:17에 만든다. 2-11 아침에 확인한다. |
| 35 | 2-11(목) 10:17 | 아이맥 | 예정 | refactor/13-u5-notify-single-channel (cf5c97647) | 알림 발송 통로를 사용자용과 관리자용 하나씩으로 모으고 안내 문구를 고친다. 가입 승인·거절 알림이 알림 채널 설정을 따른다. 매매 알림이 모두 지나가는 코드라 단독으로 낸다. #34 위에 쌓여 있고 #34 확인(2-11 아침) 뒤에 낸다. 매매 계산과 주문은 바뀌지 않고 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 fda456e05, 6284aed9f, df89ed40b, ed16eac25, cf5c97647만 옮긴다. 슬롯 deploy/0211-notify는 2-10 13:17에 만든다. 2-12 아침에 확인한다. |
| 36 | 2-12(금) 10:17 | 아이맥 | 예정 | refactor/13-u5-notify-listeners (928e6eda8) | 매매 알림 리스너를 trading, account, privacy 모듈로 옮기고 trading-notify 모듈을 없앤다. 문구와 동작은 그대로다. #35 위에 쌓여 있고 #35 확인(2-12 아침) 뒤에 단독으로 낸다. 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 4ea83e46f, 928e6eda8만 옮긴다. 슬롯 deploy/0212-listeners는 2-11 13:17에 만든다. 2-13 아침에 확인한다. |
| 37 | 2-13(토) 10:17 | 맥북 | 예정 | feat/terms-consent (c902cbadb) | 약관 동의와 만 14세 확인 기능을 꺼진 채로 낸다(`terms.versions`가 비어 있으면 동작하지 않는다). 매매 계산과 무관하다. 테이블 하나와 users 열 하나를 추가한다(root V21, 직전 이미지와 호환). **root V16~V20이 모두 적용된 뒤(#33 뒤)에만 낸다.** #36 확인(2-13 아침) 뒤 단독으로 내고, 앞 일정이 밀리면 함께 미룬다. web·worker가 모두 재기동된다. API 스펙 변경 있음(추가만). 짝 ui는 kista-ui feat/terms-consent이고 **이 api가 먼저 나가야 한다.** 약관 버전과 시행 시각을 넣어 켜는 배포는 ui 뒤의 #38이다. 고유 커밋 0ae39a025, c902cbadb만 새 패키지 이름으로 옮긴다. 기준 병합 28be38a85는 버린다. 슬롯 deploy/0213-terms. 2-14 아침에 확인한다. |
| 39 | 2-14(일) 10:17 | 아이맥 | 예정 | chore/drop-old-runtime-settings (3594d35da) | #19가 되돌리기용으로 남긴 옛 설정 행과 테이블을 지운다(root V22, trading V33). **#37(root V21)과 #28(trading V32)이 적용되고 #19 이후 이미지가 web·worker 모두에 떠 있을 때만 낸다.** #37이 밀리면 함께 미룬다. **되돌릴 수 없고, 적용한 뒤에는 #19보다 앞선 이미지로 롤백할 수 없다**(직전 이미지로는 된다). 배포 직전에 옛 설정과 새 설정을 읽기로 비교한다. 앱 동작과 스펙 변경, 짝 ui가 없다. 고유 커밋 1개만 옮긴다. 슬롯 deploy/0214-settings는 2-13 13:17에 만든다. |
| 40 | 2-16(화) 10:17 | 아이맥 | 예정 | refactor/01-d-trading-facade (37ab05e8f) | 위임만 하던 TradingExecutionFacade를 지우고 스케줄러와 컨트롤러가 서비스를 직접 부르게 한다. 주문 계산과 접수 동작은 그대로지만 매매 배치의 진입점이라 단독으로 낸다. #36 위에 쌓여 있어 그 뒤에만 나가고, #39가 정상일 때 낸다. 2-15는 미국 휴장이다. 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 하나만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0216-facade는 2-15 13:17에 만든다. 2-17 아침에 확인하고 아이맥 대기열을 마친다. |
| 41 | 2-18(목) 10:17 | 맥북 | 예정 | fix/report-error-message (b57d4e59b) | 마감 리포트가 원장 저장 뒤에 실패하면 사용자에게 결산은 끝났다고 알린다. 사용자 알림 문구만 바뀌고 재시도, 원장, 관리자 알림은 그대로다. 알림 코드를 고치는 #32~#36과 매매 배치를 고치는 #40이 끝난 뒤가 옮기기 쉬워 #40 확인(2-17 아침) 뒤에 단독으로 낸다. #15-9 뒤에만 나간다. #40이 밀리면 함께 미룬다. 마이그레이션, 스펙 변경, 짝 ui가 없다. 고유 커밋 b57d4e59b만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0218-report-message. 2-19 아침에 확인한다. |
| 42 | 2-20(토) 10:17 | 맥북 | 예정 | feat/admin-notification-settings (e98a31ccc) | 관리자마다 텔레그램 봇, 알림 수단, 알림 종류를 정하게 하고 kista-api에서 TELEGRAM_BOT_TOKEN, TELEGRAM_CHAT_ID를 없앤다. 테이블 하나를 추가한다(root V23, 직전 이미지와 호환). **#35, #36, #37, #39(root V22), #41이 모두 나간 뒤에만 낸다.** #41 확인(2-19 아침) 뒤 단독으로 내고, 앞 일정이 밀리면 함께 미룬다. 매매 계산과 무관하다. web·worker를 같은 이미지로 함께 배포한다. **배포부터 관리자가 봇을 등록할 때까지 관리자 텔레그램이 오지 않는다. 푸시 기기가 등록된 활성 관리자가 있는지 배포 직전에 읽기로 확인하고, 없으면 내지 않고 사용자에게 묻는다.** API 스펙 변경 있음(추가만). 짝 ui는 kista-ui feat/admin-notification-settings(ui #40, 2-20 10:45 목표)이고 **이 api가 먼저 나가야 한다.** 배포를 정상 확인하거나 시각이 바뀌면 ui-deploy에 알린다. 되돌릴 때는 ui를 먼저, api를 나중에 되돌린다. infra의 kista-api용 TELEGRAM_* 값은 정상 확인 뒤에 지운다(먼저 지우면 이전 이미지로 되돌릴 수 없다). 고유 커밋 9개(64c707e21..e98a31ccc)만 옮기고 기준 브랜치는 병합하지 않는다. 슬롯 deploy/0220-admin-notify. 2-21 아침에 확인한다. |
| 42-1 | 2-20(토) 10:17 | 맥북 | 예정 | fix/admin-notification-followup (fba4be79a) | #42의 보완이다. DB에 접속하지 못할 때 관리자 알림을 텔레그램으로만 보내고, 관리자 역할이 바뀌면 남은 관리자 알림 설정을 지운다. #42 위에 쌓여 있어 #42의 9개 다음에 고유 커밋 52163afe7, fba4be79a를 순서대로 옮기고 한 번에 push한다(슬롯 deploy/0220-admin-notify). #42가 밀리면 함께 밀리고 #42 없이 따로 내지 않는다. 마이그레이션, 스펙 변경, 짝 ui가 없다. |
| 38 | 2-22(월) 10:17 | 맥북 | 예정 | 브랜치와 SHA 미정. #37 배포 뒤 최신 main에서 만들어 여기에 적는다 | 약관 동의 기능을 켜는 설정이다. application.yml의 `terms.versions`에 version "2027-03-01", effective-at 2027-03-01T00:00:00+09:00을 넣는다. 배포해도 3-1 0시(KST) 전에는 동작이 바뀌지 않는다. **약관 본문이 확정되고, 본문이 든 짝 ui 배포(2-14 15:00 예정)를 확인한 뒤에만 낸다. 3-1 0시 전에 끝나야 한다.** 본문이 늦어지면 시행일, version, 이 배포를 함께 미룬다. 사용자가 12-26에 맥북 api 배포를 모두 사전 승인했다. 위 조건이 하나라도 맞지 않으면 내지 않고 묻는다. 매매 계산과 무관하고 마이그레이션과 스펙 변경이 없다. web·worker가 모두 재기동된다. 슬롯 deploy/0222-terms. 2-23 아침과 시행 직후인 3-1 아침에 확인한다. |
| 38-1 | 2-22(월) 10:17 | 맥북 | 예정 | test/order-path-gaps (c3f896988) | 주문 접수 마감, 토스 페이지 조회, 주문 상태 경합 테스트를 보강한다. 테스트와 문서, compose 주석만 바뀌어 운영 동작이 같다. #40 위에 쌓여 있어 그 뒤에만 나간다. 따로 재기동하지 않도록 #38과 한 번에 push하고(슬롯 deploy/0222-terms), #38이 밀리면 함께 밀린다. 고유 커밋 c3f896988만 새 패키지 이름으로 옮긴다. |
| 38-2 | 2-22(월) 10:17 | 맥북 | 예정 | docs/toss-fee-decision (88bc05360) | 수수료 결정 문서(decisions.md) 한 항목만 고친다. 고칠 항목이 #13에 들어 있어 그 뒤에만 나간다. #38, #38-1과 한 번에 push하고(슬롯 deploy/0222-terms), #38이 밀리면 함께 밀린다. 고유 커밋 88bc05360만 옮긴다. |
| 43 | 2-24(수) 10:17 | 맥북 | 예정 | duet/chore/11-t7-drop-detail-tables (f249a5019) | #28이 부모 컬럼으로 옮긴 옛 전략 상세 테이블 4개와 이중 쓰기를 지운다(trading V34). 매매 계산, 주문, 원장 값은 바뀌지 않는다. **되돌릴 수 없고, 적용한 뒤에는 이 배포보다 앞선 이미지로 롤백할 수 없다(자동 롤백도 실패한다).** **#28 뒤 2거래일 관찰이 정상이고, #39(trading V33)와 #42-1이 나가고, #38 확인(2-23 아침)이 정상일 때만 단독으로 낸다.** 배포 직전에 11-db-tables.md 12절의 비교 SELECT 3개가 모두 0인지 읽기로 확인한다. 하나라도 맞지 않으면 내지 않고 사용자에게 묻는다. 0이 아니어도 백필을 바로 다시 돌리지 않는다(13절). 앞 일정이 밀리면 함께 미룬다. 사용자가 12-26에 승인했고, 배포 직전에 되돌릴 수 없다는 점을 다시 알린다. web·worker를 같은 이미지로 함께 배포한다. 스펙 변경과 짝 ui가 없다. 고유 커밋 f249a5019만 새 패키지 이름으로 옮긴다. 슬롯 deploy/0224-drop-detail. 2-25 아침에 확인한다. |
| 44 | 2-25(목) 10:17 | 맥북 | 예정 | duet/fix/vr-reconfigure-race (511ca25c3) | #13-1의 후속이다. VR 재설정, 롤오버, 개장 배치 저장, DCA 설정 변경의 처리 순서를 사이클 잠금으로 맞춘다. 계산 공식은 그대로지만 주문 저장 직전 확인이 하나 늘어 매매 경로 변경으로 보고 단독으로 낸다. #42-1과 #13-1이 나가고 #43 확인(2-25 아침)이 정상일 때만 내며, 앞 일정이 밀리면 함께 미룬다. 마이그레이션, 스펙 변경, 짝 ui가 없고 직전 이미지로 되돌릴 수 있다. web·worker를 같은 이미지로 함께 배포한다. 고유 커밋 9fbe203b6, 7cba9f184, 511ca25c3만 순서대로 새 패키지 이름으로 옮긴다. **6a135622f는 #13-1의 이식본이라 옮기지 않는다. 이름이 비슷한 fix/vr-reconfigure-race(#13-1)와 바꿔 옮기지 않는다.** 슬롯 deploy/0225-vr-order. 2-26 아침에 첫 세션과 재설정 응답 시간을 확인하고, 첫 VR 롤오버 로그도 확인한다. |
| 45 | 2-26(금) 10:17 | 맥북 | 예정 | fix/dca-keep-quantity-followup (7e631fee8, duet/fix/dca-keep-quantity 7eb9d2c6e 포함) | DCA 매수에서 예수금이 수량 × 캡가에 모자라면 지정가를 기준가까지 낮춰 계획 수량을 지킨다. 기준가로도 모자랄 때만 부족 정책을 쓴다. 미리보기와 백테스트도 배치와 같은 방식으로 맞춘다. **매매 계산 변경(DCA 매수 지정가)이라 단독으로 낸다.** #42-1이 나가고 #44 확인(2-26 아침)이 정상일 때만 내며, 앞 일정이 밀리면 함께 미룬다. 고유 커밋 ea852f5e3, 7eb9d2c6e, 7e631fee8을 순서대로 새 패키지 이름으로 옮기고 한 번에 push한다. **7eb9d2c6e까지만 따로 내지 않는다**(미리보기와 백테스트가 배치와 달라진다). 마이그레이션이 없고 API 스펙은 설명만 바뀐다. 짝 ui는 kista-ui fix/dca-keep-quantity-note(ui #41, 2-26 10:45 목표)이고 **이 api가 먼저 나가야 한다.** 슬롯 deploy/0226-dca-qty. 2-27 아침에 첫 세션을 확인하고, 첫 DCA 실행일에 지정가와 수량, 미체결, 접수 거절 여부를 확인한다. |
| 46 | 2-27(토) 10:17 | 맥북 | 예정 | fix/infinite-full-withdraw-followup (9f432d669, duet/fix/infinite-full-withdraw-closes-cycle 255cfc534 포함) | 무한매수 보유를 모두 인출하면 그 자리에서 사이클을 끝내고 재시작 정책으로 새 사이클을 연다. 매매 계산은 그대로이고 투자금 인출, 전략 재개, 시드 수정, 마감 리포트의 주문 조회가 바뀐다. **원장과 마감 리포트에 닿아 단독으로 낸다.** #42-1이 나가고 #45의 첫 세션 확인(2-27 아침)이 정상일 때만 내며, 앞 일정이 밀리면 함께 미룬다. 고유 커밋 255cfc534, 9f432d669를 순서대로 새 패키지 이름으로 옮기고 한 번에 push한다. **255cfc534만 따로 내지 않는다.** 새 파일(FullWithdrawalCycleRestarter, FullWithdrawalFillRefresher, UnsettledOrders와 테스트)도 새 패키지로 옮긴다. 마이그레이션이 없고 API 스펙은 인출 설명만 바뀐다. 짝 ui는 kista-ui fix/infinite-full-withdraw-copy(d340ff6a, ui #42, 날짜 미정)이고 **이 api가 먼저 나가야 하며, api를 되돌릴 때는 ui를 먼저 되돌린다.** 슬롯 deploy/0227-full-withdraw. 다음 미국 세션 뒤(3-2 아침) 마감 리포트를 확인한다. |
| 47 | 3-2(화) 10:17 | 맥북 | 예정 | fix/vr-bootstrap-budget-followup (06a6b0e13, duet/fix/vr-bootstrap-budget fe53e2e18 포함) | VR 첫 매수가 원장 예산을 넘으면 통째로 빼지 않고 수량을 줄인다. 체결량을 모르는 같은 날 취소 매수는 VR 사이클 매수 한도에서도 뺀다. 롤오버 판정은 운영과 백테스트가 함께 쓰는 VrRollover.decide로 모은다. 원장 부족 라벨과 알림 문구는 모든 전략에서 "전략 매수 가능 금액 부족"으로 바뀐다. **매매 동작 변경(VR 매수 수량)이라 단독으로 낸다.** #42-1이 나가고 #46의 첫 세션 확인(3-2 아침)이 정상일 때만 내며, 앞 일정이 밀리면 함께 미룬다. 고유 커밋 4e69357d5, fe53e2e18, 06a6b0e13을 순서대로 새 패키지 이름으로 옮기고 한 번에 push한다. **원본 두 커밋만 따로 내지 않는다.** 마이그레이션이 없다. API 스펙은 미리보기 ledgerCheck에 필드 2개가 더해진다(추가만). 짝 ui는 kista-ui fix/next-order-trimmed-quantity(af19332c)이고 **이 api가 먼저 나가야 한다.** 새 필드가 없으면 기존 문구를 보여 주므로 api를 되돌려도 ui는 그대로 둘 수 있다. 슬롯 deploy/0302-vr-budget. 3-3 아침에 첫 세션을 확인하고, 보유 0주 VR의 첫 매수 수량과 축소 로그, 첫 롤오버일의 V′와 보류 여부를 확인한다. |

## 4. 따로 배포하지 않는 브랜치

- **#9에 포함:** duet/fix/infinite-review, duet/fix/scheduler-failure-handling, fix/infinite-review-vr-pool-limit, fix/vr-pool-limit-and-cancelled-rungs, fix/vr-recap-keep-remaining-rungs, fix/trading-rerun-duplicate-legs, fix/trading-batch-lock-release
- **#13에 포함:** fix/price-failure-followups, fix/ledger-report-completeness, fix/close-report-completeness, duet/fix/ledger-unreported-days
- **#17에 포함:** duet/chore/deps-after-boot-4.2. 번호 #15-1은 쓰지 않는다.
- **#6에 포함:** duet/test/07-t2-strategy-service-test, duet/test/07-t4-stats-asserts
- **다른 배포로 대신함:** dependabot 브랜치 2개. 자동 PR을 병합하면 main이 바뀌어 준비한 슬롯을 모두 다시 합쳐야 하므로 병합하지 않는다. 같은 갱신은 #10, #16, #17로 나간다.
- **시험 통합:** duet/integ/merge-order-2026-12-23 (2e8bb198c). 배포하지 않고 충돌 해결만 참고한다. 병합 순서가 3절과 다르고 #7-1, #8-0, #13이 없다. #13의 충돌 해결은 cad2af093을 따른다. 수동 개장은 #4의 구현을 남긴다.
- **중복:** 알림 전달 수정은 #7-1을 쓴다. duet/fix/notify-delivery는 push하지 않는다.
- **#35에 포함:** refactor/13-u5-notify-events, fix/manual-close-paused-notice, fix/resume-seed-wording

## 5. 알려진 충돌

배포를 맡은 PC가 `deploy/*` 브랜치에서 풀고 별도 검수를 받는다. 미리 풀려고 원래 브랜치를 고치지 않는다. 파일 충돌로 드러나지 않는 것은 2026-12-23 시험 병합 결과를 받아 슬롯 준비 절차에 넣었다.

- **#2와 #7-1:** PrivacyAlertNotifier, PrivacyServiceTest, ManualTradeCorrectionServiceTest
- **#4와 #9:** MarketCalendarRefreshScheduler, TradingOpenScheduler, notify.md, workflow-batch.md
- **#4와 #13:** 위 두 스케줄러, TradingBatchStep, AdminSchedulerController와 관련 테스트·문서
- **#7과 #15:** StrategyServiceTest, TestCycleOrderComputers
- **#7-1과 #8-1:** TradingPriceFetcherTest
- **#7-1과 #9, #11, #12, #13:** TelegramHttpClient와 테스트, TradingPriceFetcherTest
- **#7-1과 #10:** UserEventResubmitScheduler, EventPublicationRegistryTest
- **#8-0과 #9, #11, #12, #13:** TradingUserNotificationAdapter와 테스트. #13은 TradingReporterTest도 충돌한다.
- **#8과 #12:** FillSimulator, DcaBacktestKind
- **#8과 #15:** BacktestService, BacktestEngineTest, FillSimulator
- **#12와 #15:** FillSimulator, MockBrokerAdapter, broker.md. LIMIT_VWAP만 종가 판정으로 바꾸고 캡 있는 MOO 매수 조건은 남긴다.
- **#13과 #15:** TradingBatchGuard와 매매 문서
- **#14-1과 #2, #7-1, #8-0, #9, #11, #12, #13:** UserJpaRepository(#2), TelegramHttpClient와 테스트(나머지). TelegramHttpClient는 #7-1 슬롯에서 양쪽을 모두 살려 푼다.
- **#2-1과 #7-1, #8-0:** modules/api/user.md, modules/shared/platform.md. #14-1과는 flows.yml
- **#6의 07-t4와 #1:** BenchmarkServiceTest. 07-t4가 지운 3건을 지우는 쪽으로 푼다. 같은 값은 BenchmarkComparisonBuilderTest가 지킨다.
- **#4-1의 batch-failure-alert와 #4, #9, #11, #12, #13:** SchedulerNotifier(#4), SchedulerNotifierTest, modules/api/notify.md. 매매 잡은 FAILED만 알린다는 조건을 남기고 #4의 FAILURE_ONLY_JOBS는 지운다.
- **#13의 manual-run-lock-alert와 #4:** TradingOpenScheduler.runNow. #4의 본문에 락을 얻지 못했을 때 알리는 줄만 더한다.
- **#4-1과 #2:** FinanceCategoryService. #6과는 flows.yml
- **#6-0과 #1-2, #3-1:** 텍스트 충돌은 없지만 컴파일이 깨진다. FinanceAccountService와 테스트의 accountPort를 accountStore로, financeGroupPort를 financeGroupStore로 바꾼다. #2와는 FinanceCategoryService와 테스트, #6과는 flows.yml과 decisions.md, #12-1과는 OpenApiSchemaNameCollisionTest가 충돌한다. #6-0 뒤에 가계부 포트(`*Port`)를 쓰는 새 코드는 `*Store`로 맞춘다.
- **#6의 07-t2와 #7, #13, #15:** 모두 StrategyServiceTest를 고치지만 각각 시험 병합했을 때 충돌이 없었고 관련 테스트가 통과했다. 등록 테스트는 StrategyCreationServiceTest와 순수 규칙 테스트로 옮겨졌다.
- **#19와 앞선 배포:** #5 이후 StrategyCreationSettings, #6-0과 FinanceCategoryService·테스트·HexagonalArchitectureTest, #8-0과 kernel.md, #18과 ApplicationContextLoadTest. #15의 감사 호출은 AuditAction으로 바꿔야 컴파일된다. 새 순서에서는 #8-0이 kernel.md를, #15가 AuditAction을 푼다.
- **#5와 #2-1:** 텍스트 충돌은 없지만 AuthControllerTokenTest의 SameSite 기대값을 Lax로 고쳐야 통과한다.
- **#6-0과 #2:** FinanceOwnershipTest가 FinanceCategoryService의 새 생성자 인자 때문에 컴파일되지 않는다.
- **#6, #8:** 합치면 문서 예산을 넘는다. 슬롯에서 stats.md, platform.md와 자동 로드 문서를 줄인다.
- **#3-2의 internal-route-private, client-error-body-cap과 #12-1:** CaddyRoutingTest
- **#15-2와 #15, #20~#24:** docs/agents/workflow-ledger-price.md, flows.yml. 양쪽 내용을 모두 살린다.
- **#20~#24와 #1-3:** SchedulerLockService
- **#20~#24 옮기는 법:** 예정 브랜치를 미리 합친 로컬 기준 위에 있어 그대로 병합하지 않는다. 고유 커밋 64c46a250, ce962c457, 6036a4f4b, 0af096e41, 563e69fa0만 순서대로 옮기고 fee370c4d는 버린다.
- **여러 배포 공통:** src/test/resources/architecture/flows.yml
- **#7-2와 #7-1, #8-0:** docs의 modules/api/user.md, modules/shared/platform.md가 충돌한다. 텍스트 충돌이 없는 UserFcmCleanupListener는 컴파일이 깨진다. onSessionsRevoked를 @DurableEventListener로 바꾸고 decisions.md의 개수(6개)를 7개로 고친다.
- **#5-2와 #14-1:** modules/api/user.md, flows.yml이 충돌한다. **#7-2와 #19:** ApplicationContextLoadTest가 충돌한다.
- **#7-1을 품은 배포(#7-1, #8-0, #20~#24)와 main b0f50bff9:** deploy/hooks/epr-orphans.sh, deploy/hooks/pre-apply.sh, .github/tests/epr-orphans.bats가 수정/삭제로 충돌한다. 지우는 쪽으로 푼다. #7-1이 넣은 리스너 검사는 12-24에 kista-infra로 옮겨 반영했다(7624303).
- **#25와 #6-0:** 가계부 포트 6개와 FinanceUserDataEraseService, modules/api/finance.md. 새 코드를 `*Store`로 맞춘다. #20~#24처럼 고유 커밋만 옮긴다.
- **#6-3과 앞선 배포:** modules/api/finance.md, modules/api/user.md, FinanceCategoryService와 테스트, FinanceOwnershipTest. 새 코드가 FinanceMemberPort를 쓰면 FinanceMemberAdapter로 바꾼다. #19, #29는 single-impl-interfaces.txt와 PENDING_REMOVAL_CEILING을 남은 줄 수에 맞춘다.
- **#6-4와 #4-1:** modules/api/notify.md의 리스너 수를 8종으로 맞춘다. #7-1과는 modules/tradingcore/notify.md가 충돌한다. #29는 캘린더 갱신을 서비스로 옮기므로 알림 발행(MarketCalendarStore)이 남는지 확인한다.
- **#6-5와 #29:** testing.md 한 줄. #6-5의 문장을 두고 OrderPersistenceAdapterDbTest만 OrderStoreDbTest로 바꾼다. 항상 읽는 문서의 합계가 한도(26,000바이트)에 가까우니 #6-5 뒤의 슬롯은 push 전에 check-doc-budget.sh를 돌린다.
- **#29-1과 #15-3:** TossHttpClient.java. #15-3의 변경을 살리고 TokenCoordinator.RecoveredToken을 RecoveredToken으로 바꾼다. #29-1까지 합치면 single-impl-interfaces.txt는 0줄이어야 한다.
- **#29-2와 앞선 배포:** fable-review 지침서 00-roadmap.md, 13-unassigned-areas.md가 충돌하면 양쪽 내용을 모두 남긴다.
- **#32와 앞선 배포:** TradingErrorEvent와 InsufficientBalanceEvent의 필드가 줄어, 앞 배포가 옛 생성자를 새로 쓰면 컴파일이 깨진다. 사용자에게 보내던 TradingErrorEvent(userId, …)는 TradingProblemEvent(userId, 제목, 문장)로 옮긴다.
- **#33과 #7-2:** TokenService, RefreshTokenCookieHelper, modules/api/user.md, 테스트 3개. #7-2의 truncateUserAgent와 RETRY_WINDOW(1일)를 남기고 90일 제한을 더한다.
- **#34와 앞선 배포:** 앞 배포가 TradingOrderExecutor.reportInsufficient를 고쳤으면 그 변경을 살려 합친다.
- **#35와 앞선 배포:** #6-4의 MarketCalendarChangeNotifier는 지워진 TradingNotifyAdapter 대신 AdminNotificationRequestedEvent를 발행하게 고친다(텍스트 충돌 없이 컴파일만 깨진다). #27-1, #30, #31이 고친 NotificationRecipient, NotificationRecipients, TelegramUserNotificationAdapter와 그 테스트는 삭제 쪽으로 풀고, 바뀐 관리자 문구는 UserStatusNotifier에 옮긴다. #18, #7-2가 고친 FcmAdapter의 토큰 처리는 살린다. modules/api/notify.md와 flows.yml도 겹친다.
- **#7-3과 #29, #35:** #29에서는 ClientErrorLogController의 AppErrorLogPort를 AppErrorLogStore로 바꾸고 ClientErrorLogLimiter와 알림 호출을 남긴다. #35에서는 NotifyPort가 없어지므로 notifyError 호출을 AdminNotificationRequestedEvent.error 발행으로 바꾸고, ops package-info의 `notify :: api` 의존을 지우고, ClientErrorLogLimitTest와 ClientErrorLogControllerTest의 mock을 바꾼다(텍스트 충돌 없이 컴파일만 깨질 수 있다).
- **#14-2와 #13, #26, #36:** DcaBacktestStats.java가 충돌할 수 있다. @Schema, @Nullable, @NullMarked는 #14-2 쪽을 남기고 주석 문구는 뒤 브랜치 것을 쓴다. CyclePerformance의 strategyType·ticker와 StrategyTypeStats의 type은 문자열로 둔다. enum으로 되돌리면 스펙 스냅샷이 바뀐다.
- **#14-3과 뒤 배포:** docs/superpowers/fable-review/guides/02-persistence-and-dto.md가 #26, #27, #28, #29에서 충돌하면 "T4 실행 결과" 절과 뒤 브랜치의 절을 모두 남긴다. ExceptionMessageFormatTest가 domain/model의 요청 검증 메시지도 검사하므로 걸리면 메시지를 "~니다."로 끝낸다.
- **#14-4와 #15-4:** OrderPreviewWarning.java의 머리 주석이 충돌한다. 첫 주석 줄은 #15-4의 문장(droppedSellQuantity 포함)을 쓰고, 그 아래 #14-4의 주석 한 줄과 @Schema(name = "NextOrderWarning"), @NullMarked를 남긴다.
- **#36과 앞선 배포:** #6-4의 MarketCalendarChangeNotifier와 테스트를 calendar/adapter/out/notify로 옮기고 calendar의 allowedDependencies에 kernel을 더한다. R7(#14) 뒤의 새 이름 tradingnotify 항목을 스캔 목록, 모듈 목록, 문서에서 지운다. new TradingUserProfile 호출은 인자 2개로 맞춘다.
- **#15-4와 #27, #28, #29, #36:** TradingPreviewServiceTest가 겹친다. NextOrdersPreview에 droppedSellQuantity 자리가 생겼으니 생성자를 새로 부르는 코드에는 0을 넣는다. #27 뒤에는 새 테스트의 스텁을 Store 이름에 맞춘다.
- **#27-1과 #6-0:** 가계부 계좌 포트와 어댑터, modules/api/finance.md. 새 코드를 `FinanceAccountStore`로 맞춘다. #26~#29와는 시험 병합에서 충돌이 없었지만(12-24) #29가 포트를 지우므로 컴파일을 확인한다.
- **#27과 #14-0:** TradingCycleController의 주문 내역 조회. #27의 이름에 맞추고 hasFill 파라미터를 남긴다. 조회 SQL의 `filled_quantity > 0` 조건이 OrderStore로 옮겨졌는지 확인한다.
- **#30과 #29:** KakaoOAuthPort, KakaoUserInfo, UserServiceTest. #29가 `KakaoUserInfo`를 user/domain/model로 옮기므로 옮긴 파일에서도 email을 지운다.
- **#30과 #14-1:** UserJpaRepository의 탈퇴 쿼리. #30이 UserEntity.email을 지울 때 #14-1이 넣은 `u.email = NULL`도 지운다. 남기면 쿼리 검증에서 실패한다.
- **#39와 앞선 배포:** V17RuntimeSettingsMergeMigrationDbTest와 V23CryptoRemovalMigrationDbTest가 새 패키지 경로에 남지 않게 지운다. 대상 테이블이 없어져 실패한다.
- **#40과 #14-4, #15-4:** TradingCycleController의 취소 메서드는 반환 타입을 #14-4의 CancelResult로 두고 본문은 `return orderCancelService.cancelByCycle(id, userId);`로 한다. 미리보기 두 메서드는 tradingPreview를 부른다. TradingExecutionFacadeTest는 지우고, TradingCycleControllerTest는 #15-4의 droppedSellQuantity를 살리고 mock 이름만 맞춘다.
- **#41과 #35, #36, #40:** TradingBatchGuard는 `if (notifyUser) notifyUser(ctx, "매매 오류 발생", userMessage.get());`로 푼다. 충돌로 드러나지 않지만 TradingService.reportFailureMessage의 batchRunPort를 batchRunStore로 바꿔야 컴파일된다. 새 테스트는 그때의 저장소 이름과 TradingProblemEvent에 맞춘다. workflow-batch.md는 main 쪽 문장을 남기고 결산 완료 문구만 더한다.
- **#37과 앞선 배포:** #33과는 TokenService, TokenRefreshResult, AuthController와 테스트가 겹친다. 세션 시작 시각과 consent를 모두 남긴다. #29와는 UserService, TokenService, ApplicationContextLoadTest의 리포지토리 수와 컨트롤러 테스트 여러 개가 겹치고 포트 이름도 맞춘다. #35, #36과는 SchedulerNotifier, modules/api/notify.md, flows.yml이 겹친다. 매시 작업의 완료 알림을 빼는 목록(HOURLY_JOBS)을 살린다. #18이 추가한 DELETE /api/fcm/installations/{fid}는 SecurityRouteTableTest의 기한 지남 허용 표에 넣는다.
- **#16-1과 #7-1, #8-0, #20~#24:** modules/tradingcore/notify.md의 EPR 소유 문단. 레거시 trading.event_publication 문장은 지운다.
- **#15-3과 #9~#15-2, #20~#24:** PlatformAutoConfiguration의 @Import 목록이 충돌한다. SchedulerMetricsListener와 LockedJobRunner를 모두 남긴다. #9 뒤에는 STARTED가 없으므로 SchedulerMetricsListener의 "started" 비교 줄을 지운다. R7에서는 AppErrorRaisedListenerTest의 Class.forName 문자열 3개도 바꾼다.
- **#16-2와 #15-3:** TossHttpClient와 TossHttpClientTest. 오류 분류는 #16-2의 `TossApiException.clientError`를 남기고 #15-3의 집계를 얹는다. #29-1, #36과는 OrderSubmissionReconcilerTest가 겹친다.
- **#16-5와 #17:** docs/agents/local-dev.md. #16-5는 "통합 테스트 DB" 절에 한 줄을 더할 뿐이니 양쪽 내용을 모두 남긴다. #17 슬롯에서 푼다.
- **#16-4와 #27-3, #27-4:** deploy/server/README.md. 메리츠 토큰 롤백 주의 문단과 #16-4의 "수동 롤백" 목록, "Flyway 관련 롤백 주의"를 모두 남긴다. 다른 배포에서 docker-infra.md의 "2-role 배포"와 "Flyway 마이그레이션 backward-compat" 줄이 충돌하면 #16-4의 문장을 바탕으로 푼다.
- **#15-5와 #15, #15-3:** TradingCandidatePlanner와 테스트 3개(생성자 인자). #15-5 슬롯에서 푼다. #27 이후에는 StrategyPort의 `lockIfActive`를 Store로 옮긴다.
- **#15-6과 #13:** PlatformJsonConfig와 테스트. 양쪽을 모두 살린다. #15-3(1-7 슬롯), #29-1, #36, #37과는 TossAuthApiTest가 겹친다.
- **#38-1과 #24-1:** TradingOrderExecutorTest. 충돌하면 #24-1의 도우미를 남기고 #38-1의 새 테스트만 더한다. deploy/0222-terms 슬롯에서 푼다.
- **#15-11과 #38-2:** decisions.md의 같은 항목을 고친다. 첫 문장은 #15-11의 것을 남기고 #38-2의 재검토 조건과 토스 문장을 더한다. 다른 배포에서 이 항목이 충돌해도 첫 문장은 #15-11의 것을 남긴다. #15-11의 문장은 #13 슬롯에서 미리 넣으므로, #13이 나간 뒤에는 #15-11에서 옮길 내용이 없다.
- **#24-1과 #15, #15-3, #20~#23:** TradingService, TradingCandidatePlanner, TradingOrderExecutor와 테스트, workflow-batch.md, flows.yml. #24-1 슬롯에서 푼다. 뒤에 나가는 #27, #32, #35, #36과도 겹치며(OrderSubmissionReconciler 포함) 그 슬롯에서 푼다.
- **#15-7과 #29-1:** AccountService, MeritzAuthApi, TossAuthApi와 테스트, toss.md. #27, #27-1, #37과는 AccountService와 flows.yml을 함께 고친다.
- **#27-3과 #29 이후:** #29, #29-1, #32~#36, #40과 RefreshTokenPort, RefreshTokenStore가 겹친다. #27-3이 지운 deleteByUserIdAndUserAgent를 Store에서도 지운다. #37과는 platform.md, AuthController, DevAuthController와 테스트가 겹치며 #37 슬롯에서 푼다.
- **#27-4:** #7-1, #11-1, #20, #24와 겹치는 파일(application.yml, UserEventResubmitScheduler, ApiKeyExpiryScheduler, EventPublicationRegistryTest, AdminSettingsService, SchedulerLockService)은 deploy/0130-guards 슬롯에서 푼다. 뒤에 나가는 #29, #29-1은 AdminSettingsService와, #32~#36, #40은 AdminSettingsService, TradingUserNotificationAdapter와, #37은 SchedulerLockService와 겹칠 수 있다. #39와는 AdminSettingsService, ops.md, AuditLogPersistenceAdapterIT가 충돌하며 #39 슬롯에서 푼다. 양쪽을 모두 남긴다. SchedulerLockService.lastFinishedAt은 finished_at 기록(markFinished)에 기대므로 지우지 않는다.
- **#27-6:** AdminSettingsRequest나 RuntimeSettingsPersistenceAdapterTest가 충돌하면 main 쪽을 남기고 밴드 폭 상한 검사와 새 테스트만 더한다. spec-snapshot.json은 손으로 합치지 않고 OpenApiSpecSnapshotTest로 다시 만든다. 뒤에 나가는 #39 등에서 충돌해도 상한 검사를 남긴다.
- **#15-9와 #20 이후:** TradingReporterTest와 workflow-batch.md가 겹친다. #27, #29, #29-1, #32, #34~#36, #40은 TradingReporter도 함께 고치고, #35, #36, #40은 flows.yml도 겹친다. 원장 저장 뒤 실패해도 리포트를 보내는 부분을 남긴다. #27 이후에는 TradingReporter에 새로 들어간 TradingBatchRunPort를 그 슬롯의 이름에 맞춘다.
- **#15-9와 #15-10:** workflow-batch.md에서 충돌하면 두 문장(리포트 발송 조건, DCA 재실행 예외)을 모두 남긴다. deploy/0106-guards 슬롯에서 확인한다.
- **#15-10과 #20 이후:** scheduler-time-table.md와 workflow-batch.md가 겹친다. #27 이후에는 workflow-orders.md, OrderPort, ManualTradeCorrectionService가, #28 이후에는 trading-formulas.md도 겹친다. OrderPort에 새로 생긴 failUnsubmittedBefore와 이를 부르는 UnsubmittedOrderCleanupScheduler는 #27에서 Store 이름에 맞춘다.
- **#27-2와 #8, #13, #15, #21, #26, #27:** BacktestEngine, TradingCycleResponse, VrSummary, VrCycleRolloverService, trading-formulas.md, flows.yml, spec-snapshot.json. #27-2 슬롯에서 푼다. #28 이후 브랜치와도 같은 파일이 겹친다.
- **모든 슬롯(문서 예산):** main에 push하기 전에 `bash .github/scripts/check-doc-budget.sh`를 돌린다. 넘으면 server-deploy.yml의 bats가 실패해 배포가 막힌다. 12-26에 예정 브랜치를 차례로 합쳐 보니 #9(api/notify.md, trading.md), #12(stats.md), #13(broker.md), #15-7(항상 읽는 문서 합계), #22(api/ops.md), #27-1(api/user.md), #27-3(platform.md)에서 넘었다. platform.md는 12-26 main에서 이미 한도(8,000바이트)와 같으니 이 문서를 고치는 슬롯은 모두 확인한다. 슬롯에서 줄인다.
- **#27과 앞선 배포(12-26 통합 검증):** StrategyCycleStore.markRolloverHold, StrategyStore.lockIfActive, OrderStore.failUnsubmittedBefore가 옛 클래스와 함께 지워지지 않게 새 Store로 옮긴다. 충돌로 드러나지 않는 옛 포트 이름도 Store로 바꾼다.
- **#29와 #19(12-26 통합 검증):** StrategyCreationPolicyPort는 지우지 않는다. #19 뒤에는 모듈 방향을 뒤집는 포트다.
- **#32와 앞선 배포(12-26 통합 검증):** 접수 마감, 증권사 거절, 기준 매매표 없음 사용자 알림은 TradingProblemEvent(userId, "주문 건너뜀", 문장)로 옮긴다. TradingErrorEvent에서 userId만 빼지 않는다. TradingBatchGuard의 notifyUser(ctx, 문장)는 notifySkipped로 바꾼다.
- **#35와 #27-1, #27-4(12-26 통합 검증):** #27-1이 고친 가입 알림 문구는 UserStatusNotifier로, #27-4가 고친 API 키 만료 문구(daysLeft<0)와 테스트는 ApiKeyExpiryNotifier로 옮긴다. ops package-info에서 `notify :: api`를 지우고, KNOWN_CALLERS와 deploy/grafana/alerts.md에서 TradingNotifyAdapter를 뺀다.
- **#42와 앞선 배포:** TelegramAdapter를 AdminNotifier로 바꿨다. 앞 배포가 TelegramAdapter나 그 테스트를 고쳤으면 AdminNotifier로 옮긴다. AdminNotificationRequestedEvent.info는 첫 인자로 AdminNotificationType을(오류·경보 ERROR, 가입 SIGNUP, 작업·안내 SYSTEM), TelegramHttpClient.sendMessage는 첫 인자로 Target(ADMIN/USER)을 받는다. 텍스트 충돌 없이 컴파일만 깨질 수 있다. TelegramProperties와 application.yml, application-test.yml의 telegram 블록은 삭제 쪽을 남긴다. spec-snapshot.json은 OpenApiSpecSnapshotTest로 다시 만든다. ApplicationContextLoadTest의 리포지토리 수는 그때 값에 1을 더한다. 오류 지표의 caller 값도 AdminNotifier로 바뀌므로 이름으로 거르는 경보가 있으면 함께 고친다.
- **#42-1과 앞선 배포:** UserService.changeRole, AdminSeedPromoter(생성자에 AdminNotificationSettingsPort 추가), UserServiceTest의 captureLogs, flows.yml이 충돌할 수 있다. changeRole은 역할과 관계없이 항상 deleteByUserId를 부르는 쪽을 남긴다.
- **#42와 #38, #38-1, #38-2:** decisions.md와 flows.yml이 겹칠 수 있다. deploy/0222-terms 슬롯에서 풀고 양쪽을 모두 남긴다. application.yml의 terms.versions는 #42가 지우는 telegram 블록과 다른 자리다.
- **#43과 #28~#40, #38-1:** ApplicationContextLoadTest의 리포지토리 수는 그때 값에서 4를 뺀다. CyclePositionStoreTest, PauseDuringPlanningIT, fable-review 문서 3개도 충돌한다. deploy/0224-drop-detail 슬롯에서 푼다. #28 뒤에 옛 상세 테이블이나 Entity를 쓰는 코드를 새로 넣지 않는다.
- **#13-1과 뒤 배포:** #15-10과는 trading-formulas.md가 충돌하며 양쪽 문장을 모두 남긴다. #27에서는 StrategyCyclePersistenceAdapter.lockForUpdate의 변경을 StrategyCycleStore로 옮기고 VrReconfigureServiceTest를 맞춘다. #28의 lockForUpdate도 잠근 뒤 다시 읽으므로 한쪽만 남긴다. #13-1의 IT는 옛 상세 테이블을 직접 쓰므로 #28 슬롯에서 부모 컬럼에도 넣고 읽게, #43 슬롯에서 옛 테이블 사용을 모두 없애게 고친다. #29에서는 지워진 포트 이름을 Store로 바꾼다. 맞춘 모양은 duet/fix/vr-reconfigure-race의 6a135622f를 참고한다(IT가 부모 컬럼만 써서 #28과 #43 뒤에도 통과한다).
- **#45와 앞선 배포:** decisions.md와 flows.yml이 겹칠 수 있으며 양쪽을 모두 남긴다. spec-snapshot.json은 OpenApiSpecSnapshotTest로 다시 만든다. deploy/0226-dca-qty 슬롯에서 푼다.
- **#46과 앞선 배포:** #43, #44, #45와 하나씩 시험 병합했을 때 충돌은 없었다. 모두 합친 상태의 테스트는 deploy/0227-full-withdraw 슬롯에서 한다.
- **#47과 #43, #44:** #43과는 StrategyCycleVrEntity가 겹치며 삭제로 푼다. #44와는 세 파일이 겹친다. VrCycleRolloverService의 로그는 proceed.poolLimitRate(), 반환은 new Rollover(adjustedPool, false)로 쓴다. flows.yml 롤오버 단계는 #44의 desc를 쓰고 code 목록 끝에 VrRollover#decide를 더한다. TradingCandidatePlannerLedgerTest는 양쪽 테스트를 모두 남긴다. #45, #46과는 시험 병합에서 충돌이 없었다. deploy/0302-vr-budget 슬롯에서 푼다.

## 6. 새 작업을 시작할 때

- **기준 브랜치:** #5 배포 전에 전략·매매 코드를 고치면 origin/deploy/1229-03, 그 밖에는 origin/main에서 시작한다. #5 배포 뒤에는 모두 origin/main에서 시작한다.
- **배포 예정 브랜치 위에 쌓으면** 그 브랜치보다 먼저 배포할 수 없다. 이유와 기준 SHA를 보고한다.
- **마이그레이션:** trading V30은 #6-1이 쓴다. root V16은 #18이, root V17은 #19가 쓴다. root V18과 trading V31은 #16-1이 쓴다. root V19는 #31(2-7)이, root V20은 #33(2-9)이, root V21은 #37(2-13)이, root V22와 trading V33은 #39(2-14)가, root V23은 #42(2-20)가 쓴다. 새 root 마이그레이션은 V24부터 쓰고 #42 뒤에 배포한다. #31보다 먼저 내야 하면 번호 순서가 뒤집히므로 맥북에 알려 번호를 다시 정한다. 되돌릴 때는 이미지만 되돌리고 적용된 마이그레이션 파일은 지우지 않는다. trading V32는 #28이 쓴다. trading V34는 #43(2-24)이 쓴다. 새 trading 마이그레이션은 V35부터 쓰고 #43 뒤에 배포하며, push 전에 다른 원격 브랜치와 번호가 겹치지 않는지 확인한다. 단, #39보다 먼저 내는 #28 되돌리기용 백필은 V33을 쓰고, #39의 trading 마이그레이션을 V34로, #43을 V35로 미룬다.
- **R7(#14) 전후:** 새 브랜치는 1-8까지 배포를 끝낸다. 그때까지 배포되지 않을 브랜치는 되도록 만들지 않는다. R7 뒤에는 새 패키지 이름으로 시작한다.
- **완료 보고:** 브랜치, HEAD SHA, 기준 SHA, 고유 커밋, 품고 있는 브랜치, 매매 동작 변경 여부, 마이그레이션, API 스펙 변경과 짝 ui, 테스트 결과, 예상 충돌을 사용자에게 보고한다.

## 7. 배포 기록

| 일시 | 배포한 곳 | 내용 | 운영 SHA |
|---|---|---|---|
| 12-23 07:31 | 아이맥 | 06 T3 개장 예약 | 688391a54 |
| 12-23 10:23 | 아이맥 | #1 KB Land 수집 | 7195a2aa2 |
| 12-23 11:23 | 아이맥 | #1-1 알림 설정 조회 | afa870c0f |
| 12-23 14:24 | 맥북 | #1-2 계좌 목록 번호 노출 축소 | 83f6aa17e |
| 12-24 08:53 | 아이맥 | #1-3 설정 정리 | 101458647 |
| 12-24 10:23 | 아이맥 | #2 관리자 6개 | d31255175 |
| 12-24 11:01 | 아이맥 | 일정 밖: 배포 전 검사 스크립트를 kista-infra로 옮긴 뒤 옛 파일 삭제 | b0f50bff9 |
| 12-24 12:25 | 아이맥 | #2-1 로그인·토큰 보강 | 22e6add3f |
| 12-24 14:26 | 아이맥 | #3 VR 마지막 매도 단 | f6ffae171 |
| 12-25 08:55 | 아이맥 | #3-2 공개 경로 보강, #3-1 계좌 목록 평문 번호 제거(맥북 작업분을 함께 적용) | 30a846bb1 |
| 12-25 10:24 | 아이맥 | #4 캘린더 매일 갱신, 수동 개장 보호 | fe028f04a |
| 12-25 12:26 | 아이맥 | #4-1 가계부 보강·배치 실패 알림, #6-0 가계부 리팩토링, #5-1 토큰 수명 1시간, #5-2 로그아웃 때 스트림 종료, #2-2 로그인 후속 | b6d051e9e |
| 12-25 13:24 | 아이맥 | #18 푸시 FID 등록(root V16), #6-1 VR 롤오버 보류 알림(trading V30) | b52fafad6 |
| 12-26 08:56 | 아이맥 | #5 03 전략 축, 05 단계 G 마무리 | 55b413342 |
| 12-26 10:25 | 아이맥 | #6 통계 성과 보강, #6-3 가계부 포트 정리, #6-4 캘린더 변경 알림, #6-5 테스트 문서, #8 백테스트 수정 | 6840d01d6 |
| 12-26(토) 13:55 | 아이맥 | #19 런타임 설정 통합(root V17). 직전 6840d01d6. web·worker 모두 반영. 되돌리면 V17 때문에 다음 배포가 infra 검사에 막힌다 | a454bcf7a |

## 8. 다른 PC에 맡기는 배포

기본은 작업한 PC가 3절에 직접 넣고 배포하는 것이다. 사용자가 다른 PC에 맡기기로 한 작업만 여기에 적는다. "요청한 곳"에는 PC 이름을 적는다. 맡은 PC가 확인하고 사용자 승인을 받으면 상태를 바꾸고 3절의 번호를 적는다.

| 요청일 | 요청한 곳 | 상태 | 브랜치 (HEAD SHA) | 기준 SHA·품고 있는 브랜치 | 내용과 매매 동작 변경 여부 | 마이그레이션·스펙·짝 ui | 테스트 결과 | 희망 시기와 이유 |
|---|---|---|---|---|---|---|---|---|
| 12-23 | 맥북 | 승인됨(#1-2), 맥북이 직접 배포 | fix/list-account-no-masking (71bab31a2) | 688391a54. 품고 있는 브랜치 없음. 고유 커밋 423edbeec, 71bab31a2 | 계좌 목록 응답의 accountNo를 null로 바꾸고, 가계부 계좌에 accountNoMasked와 단건 조회(GET /api/finance/accounts/{id})를 추가한다. 매매 동작 변경 없음 | 마이그레이션 없음. API 스펙 변경 있음. 짝 ui는 kista-ui fix/finance-account-no-masked (1f9db83f, 아직 로컬)이고 이 api가 먼저 나가야 한다. ui 배포 뒤 api 후속 커밋이 하나 더 있다(작성 전) | 작업 세션 보고: 전체 테스트 통과, 별도 리뷰에서 막을 결함 없음. 병합 뒤 OpenApiSpecSnapshotTest를 다시 돌려야 한다. 3절 브랜치와 시험 병합(12-23 10:00)에서 이 브랜치가 고친 파일의 충돌 없음 | 12-23 14:17, 늦으면 가장 이른 빈 슬롯. 매매와 무관하고 운영 ui(4251b883)와 호환된다 |
| 12-23 | 아이맥(인증 검토 세션) | 승인됨(#2-1) | duet/fix/auth-token-lifetime (b2495790a) | duet/fix/admin-protection(a161d1623, #2)과 main afa870c0f를 품고 있어 #2 뒤에만 나간다. 고유 커밋 c0f2e0525, 7f8ff4fef, b2495790a | 로그인·토큰 처리 보강. 매매 계산·주문 로직 변경 없음. Redis 명령 제한 시간을 2초로 정해 web·worker 모두에 적용된다 | 마이그레이션 없음. API 스펙 스냅샷 변경 없음. Caddy 설정(kista-api.caddy) 변경 있음. 짝 ui 필수 아님. ui #8이 먼저 나가면 더 안전하다 | test 3,932건, integration 65건(5건 건너뜀) 실패 없음. Caddy 설정 검증 통과. 별도 리뷰 수행. #7-1, #8-0과 modules/api/user.md, modules/shared/platform.md, #14-1과 flows.yml 충돌 | #2 뒤 가장 이른 빈 슬롯. 보안 보강이라 미루지 않는 것이 좋다 |
| 12-23 | 아이맥(인증 검토 세션) | 승인됨(#5-1) | duet/fix/auth-access-ttl (bf8b5547f) | duet/fix/auth-token-lifetime(b2495790a)을 품고 있다. 고유 커밋 bf8b5547f | 액세스 토큰 수명을 1일에서 1시간으로 줄인다. 매매 동작 변경 없음 | 마이그레이션·스펙 스냅샷 변경 없음. **짝 ui가 먼저 나가야 한다**: kista-ui fix/trade-stream-auth-refresh (023bdead, ui #8 요청) | test 3,933건, integration 65건(5건 건너뜀) 실패 없음. 별도 리뷰 수행 | 짝 ui 배포를 확인한 뒤, R7(#14) 전 |
| 12-23 | 아이맥(가계부 검토 세션) | 승인됨(#4-1) | duet/fix/finance-review (67c46bc71) | afa870c0f. 품고 있는 브랜치 없음. 고유 커밋 67c46bc71 | 가계부 그룹 공유 규칙 보강, 목록의 카테고리 필터와 기록 점검을 집계 기준과 맞춤. 가계부 목록과 기록 점검 화면의 표시가 일부 바뀐다. 매매 동작 변경 없음 | 마이그레이션 없음. API 스펙 변경 있음(필드 추가와 설명만, 삭제 없음). 짝 ui는 작성 전이고 이 api가 먼저 나가야 한다 | test 3,920건, integration 62건(5건 건너뜀) 실패 없음. 별도 리뷰 수행. #1-2와 합친 상태에서 가계부 테스트와 스펙 스냅샷 통과. 시험 병합에서 원격 예정 브랜치와 main에 없던 새 충돌 파일은 없다. #2의 admin-audit-gaps와 FinanceCategoryService, flows.yml을 함께 고치므로 #2 뒤에 다시 합쳐 확인한다 | #1-2, #2 뒤 가장 이른 빈 슬롯, R7(#14) 전. 매매와 무관하다 |
| 12-23 | 아이맥(설정 검토 세션) | 승인됨(#1-3) | duet/fix/config-properties (101458647) | 83f6aa17e. 품고 있는 브랜치 없음. 고유 커밋 101458647 | Alpaca 키가 비면 기동을 실패시킨다. 하트비트 핑에 연결 3초·읽기 7초 제한을 둔다. 락 테이블 이름과 종료 대기 150초를 설정에서 상수로 바꾼다(값은 같다). 매매 계산·주문 로직 변경 없음. web·worker가 모두 재기동된다 | 마이그레이션 없음. API 스펙 변경 없음. 짝 ui 없음. **배포 전에 운영 컨테이너의 ALPACA_API_KEY와 ALPACA_API_SECRET이 비어 있지 않은지 확인한다**(kista-infra 암호문에는 두 키가 있다) | test 3,920건, integration 61건(5건 건너뜀) 실패 없음. 그 뒤 필수 키 테스트와 문서만 고쳤고 그 테스트를 다시 통과했다. 별도 리뷰 수행. 원격 브랜치와 duet/fix/secret-storage를 시험 병합했을 때 새로 생기는 충돌 파일 없음 | 가장 이른 빈 슬롯, R7(#14) 전. 다른 배포를 기다릴 이유가 없다 |
| 12-23 | 아이맥(의존성 검토 세션) | 승인됨(#16) | duet/chore/actions-minor-patch (1aad158f6) | 83f6aa17e. 품고 있는 브랜치 없음. 고유 커밋 1aad158f6 | GitHub Actions 3개 갱신(setup-java 6.3.0, create-github-app-token 3.4.0, docker/login-action 4.8.0). 앱 코드와 매매 동작 변경 없음. 배포 워크플로 자체가 바뀌고, 컴파일 경고·오류가 PR 주석으로 달리지 않는다(로그에는 남는다) | 마이그레이션·스펙 변경, 짝 ui 없음 | actionlint와 bats 통과, 액션 SHA와 태그 일치 확인, 같은 변경의 dependabot PR CI 통과. 이 커밋만 main에 올리면 이미지 빌드와 앱 배포가 없어 plan 잡의 App 토큰 발급까지만 확인된다. GHCR 로그인은 server-deploy.yml을 build_only=true로 수동 실행해 확인한다. 별도 리뷰 수행. 예정 브랜치와 충돌 없음 | R7 관찰 뒤(1-12 이후). 배포 워크플로가 깨지면 뒤 배포가 모두 막히므로 다른 배포가 없는 날이 좋다 |
| 12-23 | 아이맥(의존성 검토 세션) | 승인됨(#17) | duet/chore/deps-after-boot-4.2 (290c6dc6b) | duet/chore/boot-4.2.0(b90f7c59a, #10)을 품고 있어 #10 뒤에만 나간다. 고유 커밋 290c6dc6b | firebase-admin 9.12.0, okhttp mockwebserver3 5.5.1(테스트 전용), Gradle 9.9.4, 쓰지 않는 swagger 카탈로그 항목 삭제. 매매 동작 변경 없음. web·worker가 모두 재기동된다 | 마이그레이션·스펙 변경, 짝 ui 없음 | main 83f6aa17e와 합친 상태에서 test 3,944건, integration 56건(LiveIT 제외), bootJar 실패 없음. 그 뒤 주석 한 줄만 고쳐 컴파일을 확인했다. 별도 리뷰 수행. 예정 브랜치와 새 충돌 없음 | R7 관찰 뒤(1-12 이후). 패키지 이름과 무관해 #10 뒤라면 앞당길 수 있다 |
| 12-23 | 아이맥(의존성 검토 세션) | 승인됨(#17) | duet/chore/springdoc-3.3.0 (13f893b4e) | duet/chore/deps-after-boot-4.2(290c6dc6b)를 품고 있다. 고유 커밋 13f893b4e | springdoc 3.3.0(swagger-core 3.0.0). 운영에서는 API 문서를 꺼 두어 로컬 문서와 ui 타입 생성에만 쓴다. 매매 동작 변경 없음 | 마이그레이션 없음. API 스펙 스냅샷 변경 없음. 짝 ui 없음 | main 83f6aa17e와 합친 상태에서 test 3,944건, integration 56건(LiveIT 제외) 실패 없음. 버전 한 줄 변경이라 별도 리뷰는 하지 않았다 | 위 브랜치와 함께 또는 그 뒤 |
| 12-23 | 아이맥(의존성 검토 세션) | 승인됨(#18) | duet/feat/fcm-fid (c8dc0e14c) | 83f6aa17e. 품고 있는 브랜치 없음. 고유 커밋 c8dc0e14c | 푸시 발송 대상으로 FID(Firebase 설치 ID)를 받아 기존 토큰과 함께 쓴다. 매매 계산·주문 로직 변경 없음. 푸시는 worker도 보내므로 web·worker를 함께 배포한다 | **root V16**(새 테이블 추가뿐이라 직전 이미지와 호환). 원격 브랜치에 같은 번호 없음(12-23). API 스펙 변경 있음(추가만). 짝 ui는 작성 전이고 **이 api가 먼저 나가야 한다**. ui가 나간 뒤 api를 되돌리면 ui도 함께 되돌린다 | test 3,927건, integration 57건(LiveIT 제외) 실패 없음. 별도 리뷰 수행. R7 뒤 새 main으로 옮기면 패키지 이름이 바뀌므로 다시 테스트하고 V16 번호를 다시 확인한다. ApplicationContextLoadTest의 리포지토리 수(40→41)도 맞춘다. flows.yml이 여러 브랜치와, decisions.md가 duet/refactor/13-u4-daily-cycle-book과 충돌한다 | R7(#14) 관찰 뒤. 급하지 않다(기존 토큰 방식이 정상 동작한다). 실기기 푸시 수신은 아직 확인하지 않았다 |
| 12-23 | 아이맥(07 T2 세션) | 승인됨(#17) | duet/test/07-t2-strategy-service-test (81d729ee3) | b03695a13. duet/refactor/03-strategy-axis-on-1230(#5)을 품고 있어 #5 뒤에만 나간다. 고유 커밋 6b55a58aa, 81d729ee3 | StrategyServiceTest의 등록 규칙 테스트를 순수 규칙 테스트와 등록 흐름 테스트로 나눈다. 본문은 주석 한 곳만 바뀐다. 매매 동작 변경 없음 | 마이그레이션·스펙 변경, 짝 ui 없음 | test 3,864건 실패 없음. integration은 돌리지 않았다(테스트와 주석만 변경). 본문 규칙 47곳을 깨뜨려 새 테스트가 모두 잡는 것을 확인했다. 별도 리뷰 수행. #19와는 StrategyCreationSettings가 충돌하는데 #5와 #19의 기존 충돌이다 | #15 뒤. 급하지 않다 |
| 12-24 | 아이맥(운영 지표 세션) | 승인됨(#15-3) | duet/feat/ops-metrics (b7aca5255) | d31255175. 품고 있는 브랜치 없음. 고유 커밋 b7aca5255 | 운영 지표 카운터(오류 보고, 증권사 호출 결과, 스케줄러 성공 시각, 주문 접수 결과)와 Grafana 경보 문서를 추가한다. 매매 계산·주문 동작 변경 없음. 주문 접수와 증권사 호출 코드에 집계만 더한다. web·worker가 모두 재기동된다 | 마이그레이션·스펙 변경, 짝 ui 없음 | test 3,970건, integration 68건(5건 건너뜀) 실패 없음. 별도 리뷰 수행. #9, #11, #12, #13과 이를 품은 #15-2, #20~#24와 PlatformAutoConfiguration이 새로 충돌한다(@Import 목록, 양쪽을 모두 살린다). #15-2와 시험 병합해 관련 테스트와 아키텍처 테스트 통과 | R7(#14) 관찰 뒤, 새 패키지 이름으로 옮긴 뒤 가장 이른 빈 슬롯. 매매와 무관하다 |
| 12-26 | 맥북 | 승인됨(#43) | duet/chore/11-t7-drop-detail-tables (f249a5019) | fba4be79a(#42-1). fix/admin-notification-followup을 품고 있어 #42-1 뒤에만 나간다. 고유 커밋 f249a5019 하나만 옮긴다 | 11 T7의 2단계다. #28이 부모 컬럼으로 옮긴 옛 전략 상세 테이블 4개와 이중 쓰기를 지운다. 매매 계산, 주문, 원장 값 변경 없음. web·worker를 같은 이미지로 함께 배포한다 | **trading V34. 되돌릴 수 없고, 적용한 뒤에는 이 배포보다 앞선 이미지로 롤백할 수 없다(자동 롤백 포함).** 원격 브랜치에 같은 번호 없음(12-26). V34는 옛 테이블과 부모 컬럼의 값이 다르면 지우지 않고 멈춘다. #28 되돌리기용 백필이 V33을 써서 #39가 V34로 밀리면 V35로 고친다. API 스펙 변경과 짝 ui 없음 | test 4,477건, integration 103건(LiveIT 제외) 실패 없음. 별도 리뷰 수행. 마이그레이션 검사 통과. 문서 예산은 기준 브랜치에서부터 6개 파일이 넘고 이 커밋은 그 파일을 고치지 않는다. #28~#40과 #38-1 브랜치에 고유 커밋만 옮기면 본문 코드는 충돌하지 않고 ApplicationContextLoadTest(리포지토리 수 -4), CyclePositionStoreTest, PauseDuringPlanningIT와 fable-review 문서 3개가 충돌한다 | #38(2-22) 다음 빈 날. **#28 배포 뒤 2거래일 관찰을 마치고 #39(trading V33)가 적용된 뒤에만 낸다.** 배포 직전에 11-db-tables.md 12절의 비교 SELECT 3개가 모두 0인지 읽기로 확인한다. 0이 아니면 백필을 바로 다시 돌리지 말고 멈춘다(13절). 사용자가 12-26에 등록과 배포를 승인했다 |
| 12-26 | 맥북 | 승인됨(#44) | duet/fix/vr-reconfigure-race (511ca25c3) | fba4be79a(#42-1). fix/admin-notification-followup과 fix/vr-reconfigure-race(#13-1)의 이식본 6a135622f를 품고 있어 #42-1, #13-1 뒤에만 나간다. **6a135622f는 #13-1로 이미 나가므로 옮기지 않고** 고유 커밋 9fbe203b6, 7cba9f184, 511ca25c3만 순서대로 옮긴다 | VR 재설정, 롤오버, 개장 배치 저장의 처리 순서를 사이클 잠금으로 맞춘다. DCA 설정 변경도 같은 잠금을 쓴다. 매매 계산 공식은 그대로다. 배치의 주문 저장 직전 확인이 하나 늘어 매매 경로 변경으로 본다. web·worker를 같은 이미지로 함께 배포한다 | 마이그레이션·스펙 변경, 짝 ui 없음. 직전 이미지로 되돌릴 수 있다 | test 4,488건, integration 112건(LiveIT 제외) 실패 없음. 별도 리뷰에서 막을 문제 없음. 문서 예산은 기준 브랜치에서부터 6개 파일이 넘고 이 브랜치가 더 늘리지 않는다. #43(f249a5019)과 충돌 없이 합쳐지고 합친 상태에서 경합 IT 통과. IT는 부모 컬럼만 써서 #43 뒤에도 고칠 것이 없다. duet/fix/vr-bootstrap-budget은 원격에 아직 없어 확인하지 못했다. 겹치면 늦게 들어가는 쪽이 VrCycleRolloverService의 rolloverLocked 호출부를 맞춘다 | #38(2-22) 뒤, 다른 매매 변경과 다른 날 단독. duet/fix/vr-bootstrap-budget과 같은 날이면 그 뒤. 배포 뒤 첫 VR 롤오버 로그와 재설정 응답 시간을 확인한다 |
| 12-26 | Claude Duet(클라우드 세션) | 승인됨(#46), 맥북이 배포 | duet/fix/infinite-full-withdraw-closes-cycle (255cfc534). **따로 내지 않고 후속 fix/infinite-full-withdraw-followup (9f432d669)과 한 번에 낸다** | fba4be79a(#42-1). fix/admin-notification-followup을 품고 있어 #42-1 뒤에만 나간다. 고유 커밋 255cfc534 하나만 옮긴다. 패키지는 아직 com.kista.tradingcore.*라 R7 뒤 이름으로 옮겨야 한다 | 무한매수 보유를 모두 인출하면 그 자리에서 사이클을 끝내고(종료 원장 = 인출 뒤 예수금) 커밋 뒤 재시작 정책으로 새 사이클을 연다(정지 전략은 재개 때). 오늘·다음 거래일 체결 전 주문이나 리포트 전 취소 매수의 체결분이 있으면 전량 인출을 400으로 거절한다. 매매 계산은 그대로이고 인출 경로만 바뀐다. PRIVACY·DCA·VR은 그대로(2026-12-26 사용자 결정) | 마이그레이션 없음. API 스펙은 인출 설명만 바뀐다(오류 응답은 기존 400 형식). 짝 ui는 kista-ui fix/infinite-full-withdraw-copy(d340ff6a)이고 이 api가 먼저 나가야 한다 | test 4,496건, integration 108건(LiveIT 5건 건너뜀) 실패 없음. 실 DB 테스트로 인출 뒤 다음 마감 리포트가 새 사이클 0회차로 도는 것과 완료·새 사이클 알림이 한 번씩인 것을 확인. 문서 예산은 기준 브랜치에서부터 5개 파일이 넘고 이 커밋은 그 파일을 고치지 않는다(trading.md는 예산 안으로 줄임). #44(511ca25c3)와 시험 병합에서 충돌 없음. 같은 날 만든 DCA 수량 지키기·VR 첫 매수 예산 브랜치와 decisions.md, flows.yml이 겹칠 수 있다 | #38(2-22) 뒤 빈 날, DCA 수량 지키기와 다른 날 단독. 배포 뒤 첫 무한매수 0주 인출이 있으면 사이클 종료, 새 사이클 시드, 알림을 확인한다 |
| 12-26 | Claude Duet(클라우드 세션) | 승인됨(#45), 맥북이 배포 | duet/fix/dca-keep-quantity (7eb9d2c6e). **따로 내지 않고 후속 fix/dca-keep-quantity-followup (7e631fee8)과 한 번에 낸다** | fba4be79a(#42-1). fix/admin-notification-followup을 품고 있어 #42-1 뒤에만 나간다. 고유 커밋 ea852f5e3, 7eb9d2c6e만 순서대로 옮긴다. 패키지는 아직 com.kista.tradingcore.*라 R7 뒤 이름으로 옮겨야 한다 | DCA 매수 수량 지키기(2026-12-26 사용자 결정). 예수금이 수량 × 캡가에 모자라면 지정가를 floor(예수금 ÷ 수량)까지 낮춰 계획 수량을 내고, 기준가보다 낮아질 때만 부족 정책(REJECT 건너뜀, PARTIAL 축소)을 쓴다. 같은 배치 매수 규칙 여럿은 공통 지정가. **매매 계산 변경 있음(DCA 매수 지정가).** 백테스트 "매수 회차마다 입금"의 부족분 충전 기준이 수량 × 기준가로 바뀌어 결과가 바뀐다. 매도·조건·기준가는 그대로. decisions.md에 PRIVACY 최소 시드 항목을 더했다(코드 변경 없음) | 마이그레이션 없음. API 스펙은 설명만 바뀐다(DcaBacktestStats 2줄). 메타의 현금 흐름 설명 문구가 바뀐다. 짝 ui는 kista-ui fix/dca-keep-quantity-note(ui #41, 2-26 10:45 목표)이고 api 다음에 바로 낸다 | test 4,501건, integration 108건(LiveIT 5건 건너뜀) 실패 없음. 스펙 스냅샷 재생성. DCA 백테스트 골든은 바뀌지 않았다(그 시나리오는 예수금이 늘 캡가 이상). 문서 예산은 기준 브랜치에서부터 넘은 6개 파일 외에 새로 넘은 파일 없음. #44(511ca25c3), #43(f249a5019), duet/fix/infinite-full-withdraw-closes-cycle과 시험 병합에서 충돌 없음. 같은 날 만드는 VR 첫 매수 예산 브랜치와 decisions.md, flows.yml이 겹칠 수 있다 | 맥북 #45(2-26), 단독. 미국 거래일 아침에 확인한다. 배포 뒤 첫 DCA 실행일에 예수금 = 회차 금액인 전략이 계획 수량을 낮춘 지정가로 냈는지 주문 내역과 dca_execution으로 확인한다 |
| 12-26 | Claude Duet(클라우드 세션) | 승인됨(#47), 맥북이 배포 | duet/fix/vr-bootstrap-budget (fe53e2e18). **따로 내지 않고 후속 fix/vr-bootstrap-budget-followup (06a6b0e13)과 한 번에 낸다. 스펙과 짝 ui는 #47 줄을 따른다** | fba4be79a(#42-1). fix/admin-notification-followup을 품고 있어 #42-1 뒤에만 나간다. 고유 커밋 4e69357d5, fe53e2e18만 순서대로 옮긴다. 패키지는 아직 com.kista.tradingcore.*라 R7 뒤 이름으로 옮겨야 한다 | VR 첫 매수 예산 축소와 롤오버 규칙 통합(2026-12-26 사용자 결정, VR 점검 V5·구조 4). 4e69357d5: 보유 0주의 첫 매수(bootstrap)가 원장 예산을 넘으면 통째로 빠지지 않고 floor(예산 ÷ 주문가)주로 줄여 낸다. 1주도 못 사면 지금처럼 거절한다. **매매 계산 변경 있음(VR 첫 매수 수량, 원장 예산이 모자랄 때만).** fe53e2e18: 롤오버 판정 규칙을 운영과 백테스트가 함께 쓰는 VrRollover.decide 하나로 모은다. 롤오버는 동작이 같다 | 마이그레이션·스펙 변경, 짝 ui 없음. 보류 사유 enum의 패키지만 옮겼고 저장값은 그대로다. 직전 이미지로 되돌릴 수 있다 | test 4,490건, integration 103건(LiveIT 제외) 실패 없음. VR 백테스트 골든은 두 커밋 모두 바뀌지 않았다. 문서 예산은 기준 브랜치에서부터 넘은 6개 파일 외에 새로 넘은 파일 없음. #44(511ca25c3)와 VrCycleRolloverService의 rolloverLocked 끝부분 2줄, flows.yml 롤오버 단계 code 목록이 충돌한다. 양쪽을 살려 풀면 관련 테스트가 통과한다(시험 병합으로 확인). #43(f249a5019)과는 StrategyCycleVrEntity가 충돌한다(#43이 지운 파일에 이 브랜치가 import 한 줄만 바꿈, 삭제로 풀면 된다). DCA 수량 지키기(7eb9d2c6e), 무한매수 사이클 닫기(255cfc534)와는 충돌 없음 | #38(2-22) 뒤, DCA 수량 지키기·무한매수 사이클 닫기와 다른 날, 단독. 배포 뒤 첫 롤오버일의 V′와 보류 여부가 전과 같은지(관리자 로그), 보유 0주 VR 전략이 있으면 첫 매수 수량을 확인한다 |

fix/list-account-no-masking 답변(12-23, 아이맥): 작업한 PC가 3절에 일정을 추가해 직접 배포한다. 아이맥은 배포하지 않는다. 검토에서 막을 것은 없었다. main afa870c0f에 충돌 없이 합쳐지고, 합친 상태에서 test 3,918건과 integration 61건이 실패 없이 끝났다. 3절의 어느 브랜치와도 새로 충돌하지 않는다. 운영 ui 4251b883은 계좌 목록의 accountNo를 쓰지 않아 api가 먼저 나가도 된다. 짝 ui fix/finance-account-no-masked는 kista-ui 원격에 아직 없다.

#10 참고(12-23, 아이맥 의존성 검토 세션): duet/chore/boot-4.2.0은 main에 spring-boot-opentelemetry가 들어오기 전에 갈라져 이 의존성이 없다. main과 합치면 남고, 합친 상태의 OtlpMetricsExportWiringTest가 Boot 4.2에서 통과했다. 슬롯에서 충돌을 풀 때 build.gradle.kts의 이 의존성을 지우지 말고 같은 테스트를 다시 돌린다.

상태는 `요청`, `확인 중`, `승인됨(#번호)`, `보류`, `취소` 중 하나다. 이미 적은 요청의 SHA가 바뀌면 그 줄을 고치고 상태를 `요청`으로 되돌린다. 3절에 들어간 브랜치를 바꿔야 하면 고치기 전에 여기에 이유를 적고 답을 기다린다.

### 고치는 방법

1. `git fetch origin`으로 최신 문서를 받은 뒤 그 위에서 고친다. main 작업 폴더와 섞이지 않게 임시 워크트리를 쓴다.
   `git worktree add --detach <임시 폴더> origin/docs/deploy-queue`
2. `DEPLOY_QUEUE.md`만 커밋하고 `git push origin HEAD:refs/heads/docs/deploy-queue`로 올린다.
3. push가 거절되면 다른 쪽이 먼저 고친 것이다. `git fetch origin && git rebase origin/docs/deploy-queue`로 합친 뒤 다시 push한다. force push는 하지 않는다.
4. 끝나면 임시 워크트리를 지운다.
