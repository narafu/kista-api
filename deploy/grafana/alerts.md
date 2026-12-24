# Grafana Cloud 경보 규칙

경보 규칙은 저장소가 배포하지 않는다. 사용자가 Grafana Cloud(Alerting → Alert rules)에서 직접 만들고, 이 문서를 원본으로 삼는다. 식을 바꾸면 여기도 고친다.

## 공통 설정

- 알림처(Contact point)는 이메일이다. 텔레그램이 막혀도 받기 위해서다.
- 식이 조건(`> 0` 등)까지 담고 있어 결과가 있으면 경보다. 결과가 없는 상태가 정상이므로 **No data는 `Normal`**, Error는 `Alerting`으로 둔다.
- 평가 주기는 1분. 따로 적지 않은 규칙은 지속 시간(Pending period) 0으로 둔다.
- 지표는 60초마다 OTLP로 간다. 새 지표를 실은 첫 배포 뒤 Explore에서 `{application="kista-api"}`로 실제 이름을 확인하고 규칙을 만든다. 아래 이름은 로컬 Prometheus의 OTLP 수신으로 확인했고 Grafana Cloud에서는 아직 확인하지 않았다.
- `increase()`는 새로 생긴 시리즈의 첫 값을 증가로 보지 않는다. `kista_app_errors_total`·`kista_broker_calls_total`·`kista_orders_submit_total`은 기동 때 0으로 등록해 두었다. 첫 발생 때 생기는 시리즈(HTTP 5xx, 텔레그램 실패)는 `unless … offset`으로 첫 건을 잡는다.
- kista-web은 교체하는 동안 새·옛 컨테이너가 같은 라벨로 지표를 보낸다. 값이 번갈아 들어와 그 몇 분 동안 `role="web"` 경보가 잘못 울릴 수 있다.

## 기본 지표

### A1 지표 끊김 (role마다 규칙 하나)

```promql
absent_over_time(process_uptime_milliseconds{application="kista-api",role="worker"}[10m])
```

```promql
absent_over_time(process_uptime_milliseconds{application="kista-api",role="web"}[10m])
```

### A2 재기동

배포할 때마다 10분 동안 울린다. 배포하지 않은 시각에 울리면 비정상 재기동이다.

```promql
process_uptime_milliseconds{application="kista-api"} < 600000
```

### A3 오류 로그

```promql
sum by (role) (increase(logback_events_total{application="kista-api",level="error"}[10m])) > 0
```

### A4 웹 5xx

상태·경로별 시리즈가 첫 5xx 때 생기므로 뒤쪽 식이 첫 건을 잡는다.

```promql
sum(increase(http_server_requests_milliseconds_count{application="kista-api",status=~"5.."}[10m])) > 0
or
sum(http_server_requests_milliseconds_count{application="kista-api",status=~"5.."} unless http_server_requests_milliseconds_count{application="kista-api",status=~"5.."} offset 10m) > 0
```

### A5 DB 풀 대기 (지속 시간 5분)

```promql
max by (role) (hikaricp_connections_pending{application="kista-api"}) > 0
```

### A6 텔레그램 발송 실패

`fix/notify-delivery`(배포 일정 #7-1)가 나간 뒤에 만든다.

```promql
sum by (role, target) (increase(telegram_send_failures_total{application="kista-api"}[15m])) > 0
or
sum by (role, target) (telegram_send_failures_total{application="kista-api"} unless telegram_send_failures_total{application="kista-api"} offset 15m) > 0
```

## 직접 만든 지표

### M1 관리자 오류 — `kista.app.errors`

관리자 오류 알림과 웹 500을 센다. DB 저장이나 텔레그램 발송이 실패해도 남는다. 배치가 '완료'로 끝나 healthchecks.io에 성공 핑이 가도, 전략별 실패는 `caller="TradingNotifyAdapter"`로 잡힌다. 브라우저 오류 리포트는 세지 않는다.

```promql
sum by (caller) (increase(kista_app_errors_total{application="kista-api"}[10m])) > 0
```

### M3 증권사 호출 — `kista.broker.calls`

논리 호출 1건의 최종 결과를 한 번 센다. 연결 테스트와 토큰 발급 요청 자체는 세지 않는다.

| `outcome` | 뜻 |
|---|---|
| `ok` | 성공 |
| `rejected` | 증권사가 응답으로 거절. 자료 없음 같은 정상 거절도 있어 장애율에 넣지 않는다 |
| `rate_limited` | 호출 한도 |
| `token_rejected` | 토큰 확보·복구 실패, 재시도 소진. 토큰 발급 중 통신 실패도 포함 |
| `io_error` | 통신 실패. Toss는 5xx와 해석할 수 없는 응답도 포함 |
| `error` | 그 밖. Meritz의 해석할 수 없는 응답(게이트웨이 5xx 등), 호출 대기열 과다, 인터럽트 |

토큰 실패:

```promql
sum by (broker) (increase(kista_broker_calls_total{application="kista-api",outcome="token_rejected"}[30m])) > 0
```

장애율 20% 초과. 호출이 적을 때 한두 건으로 울리지 않게 15분 동안 10건을 넘을 때만 본다.

```promql
sum by (broker) (increase(kista_broker_calls_total{application="kista-api",outcome=~"io_error|error"}[15m]))
  / sum by (broker) (increase(kista_broker_calls_total{application="kista-api"}[15m])) > 0.2
and sum by (broker) (increase(kista_broker_calls_total{application="kista-api"}[15m])) > 10
```

### M4 수집기 미실행 — `kista.scheduler.last.success`

작업마다 규칙을 하나씩 만든다. 라벨은 `scheduler`다(`job`은 Grafana로 옮길 때 서비스 이름이 덮어쓴다). 뒤쪽 식은 조회 구간에 성공이 한 번도 없을 때 울린다. 그래서 **배포 뒤 그 작업이 처음 성공한 다음에 만든다**(주간 작업은 토요일 08:10 이후).

매일 도는 작업:

```promql
time() - max(max_over_time(kista_scheduler_last_success_seconds{application="kista-api",scheduler="공포탐욕지수 수집 스케쥴러"}[3d])) > 26 * 3600
or
absent_over_time(kista_scheduler_last_success_seconds{application="kista-api",scheduler="공포탐욕지수 수집 스케쥴러"}[3d])
```

- `공포탐욕지수 수집 스케쥴러`
- `벤치마크 ETF 지수 종가 동기화 스케쥴러`
- `만료 RT 정리 스케쥴러`

매주 토요일에 도는 작업:

```promql
time() - max(max_over_time(kista_scheduler_last_success_seconds{application="kista-api",scheduler="KB Land 주택 벤치마크 수집 스케쥴러"}[10d])) > 8 * 86400
or
absent_over_time(kista_scheduler_last_success_seconds{application="kista-api",scheduler="KB Land 주택 벤치마크 수집 스케쥴러"}[10d])
```

- `KB Land 주택 벤치마크 수집 스케쥴러`
- `KB Land 주간 아파트 매매가격지수 수집 스케쥴러`

개장·마감 배치의 미실행은 healthchecks.io가 본다. `SchedulerJobRunner`를 거치지 않는 작업(API 키 만료 점검, 개장 전 부족 경고, 가계부 리마인더)은 이 지표에 없다. 수동 실행은 이름이 달라(`… 수동`) 자동 실행의 성공 시각을 바꾸지 않는다. 실행 횟수는 `kista_scheduler_runs_total{scheduler,outcome}`에 있고, 실패는 A3·M1이 알린다. 단 매매 배치가 재기동으로 중단된 경우는 warn 로그만 남아 healthchecks.io가 본다.

### M5 주문 접수 — `kista.orders.submit`

배치 주문 1건의 접수 결과를 센다. 아래 결과는 증권사와 DB를 직접 대조해야 한다.

```promql
sum by (broker, outcome) (increase(kista_orders_submit_total{application="kista-api",outcome=~"unknown|claim_failed|record_failed|cancel_after_change_failed"}[10m])) > 0
```

| `outcome` | 뜻 |
|---|---|
| `placed` | 접수하고 PLACED로 기록 |
| `rejected` | 확정 거절. 종료 요청으로 보내지 않은 주문도 포함 |
| `insufficient_funds` | 잔고·수량 부족 거절. 사용자에게 알리는 일이라 경보에서 뺀다 |
| `unknown` | 접수 여부 불명, 또는 거절을 FAILED로 기록하지 못함. 뒤에 대사로 풀려도 줄지 않는다 |
| `claim_failed` | 접수 전 선점 기록 실패. 미접수 |
| `record_failed` | 접수됐으나 PLACED 기록 실패 |
| `cancel_after_change_failed` | 접수 중 DB 상태가 바뀌었는데 증권사 주문을 취소하지 못함(취소 실패 또는 이미 체결) |

접수 전에 취소된 주문처럼 정상적으로 건너뛴 것은 세지 않는다.

## 콘솔에서 확인할 것

- healthchecks.io: 개장·마감 체크에 이메일 알림이 켜져 있는지
- UptimeRobot: 헬스체크 모니터에 이메일 알림이 켜져 있는지
