## com.kista.shared.contract

com.kista.shared.contract/  ← Published Language. `@ApplicationModule(Type.OPEN)` — 프로세스 경계를 넘는 wire 타입만 둔다: 외부 FIDA 프로젝트가 호출하는 `POST /api/internal/fida-orders` body와 Redis Pub/Sub payload. 단계 X에서 root↔trading-core 내부 API 타입(trading·account·stats·나머지 privacy)은 소비 모듈(`api.ops`)로 옮겼고 contract에는 FIDA 2종과 `TradeEventEnvelope`/`TradeEventMessage`만 남는다(R 단계에서 위치 재판정). sharedkernel(도메인 어휘)과 별개 — 여기는 wire 스키마이고 **필드명이 곧 계약**이다
  규칙          ← 불변 record만. 참조 허용은 JDK + `com.kista.shared.kernel`(실제 참조: `StrategyTicker`·`OrderDirection`·`OrderType`·`Currency` — 그래서 이 4타입은 kernel에 남는다) + Jackson/Swagger/Bean Validation 어노테이션(+ package-info의 Modulith 선언)뿐 — `HexagonalArchitectureTest.contract_must_not_depend_on_other_modules`(다른 com.kista 모듈 금지)와 `contract_must_only_depend_on_allowed_packages`가 강제. 로직은 없다(예외: `TradeEventMessage.buy/sell`은 Instant.now()를 채우는 값 생성 편의)
  잠금          ← `HexagonalArchitectureTest.contract_must_*`(참조 패키지 화이트리스트·다른 모듈 금지). 옛 `InternalApiContractTest`(핸들러 타입 검사)는 내부 API와 함께 삭제됐다
  privacy/      ← FidaOrderRequest·Response — **외부 FIDA 프로젝트도 호출하는 `POST /api/internal/fida-orders`**의 body라 JSON 필드명·shape(`releaseDate` + `@JsonAlias("tradeDate")` 등)을 바꾸면 안 된다
  notify/       ← TradeEventMessage(SSE 이벤트 body이자 Redis payload — kista-ui 소비)/TradeEventEnvelope(`{userId, event}` 발행 단위)
  sharedkernel에 남는 통합 타입 ← `AppErrorRaisedEvent`/`UserDeletedEvent` — 이벤트 FQCN을 옮기면 `event_publication` replay가 `ClassNotFoundException`으로 깨지므로(docker-infra.md "배포 직전 EPR 정리 런북") contract로 옮기지 않았다
  변경 시 주의  ← kista-web·kista-worker는 role별 순차 교체라 구버전과 겹친다 — contract 필드 추가는 양쪽이 무시/기본값으로 견디도록 nullable·additive로, 삭제·리네임은 두 배포에 분리한다(Flyway expand/contract와 같은 원칙). 응답 record에 필드를 추가해도 구버전 소비자는 미지 필드를 무시한다(Spring Boot 기본 `FAIL_ON_UNKNOWN_PROPERTIES=false`)
