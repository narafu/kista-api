## com.kista.api.admin (`:api`)

R5까지 리스너 2개(`AppErrorRaisedListener`·`UserSeedPromotedAuditListener`, `adapter/in/event`)만 남은 모듈이다. 나머지 관리자 코드는 R3에서 `api.ops`로 옮겼다 → `ops.md`.

- 리스너를 R3에서 같이 옮기지 않은 이유: EPR `listener_id`가 리스너 FQCN이라 패키지 이동이 고아 row를 남긴다. R5 커밋이 리스너 이동만 담는다(05 17절).
