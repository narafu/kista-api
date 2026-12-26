## com.kista.api.user — 로그인 세션

### Refresh Token 회전(RTR)
- 후계 RT는 결정적이다: `RefreshTokenSuccessorDeriver`가 `base64url(HMAC(HMAC(aesKey, "kista-rt-successor-v1"), rawRT))`로 유도한다. 같은 RT를 재제시(응답 유실 재시도·동시 경쟁 패자)하면 회전 후 1일(`RETRY_WINDOW`) 안일 때 같은 후계를 반환하고 재-insert하지 않는다. 넘으면 이 기기만 401이고 미사용 후계를 지운다(전체 폐기 없음).
- 후계를 이미 쓴 뒤(`rotated_at` 있음) 회전 RT를 재제시하면 재사용 공격으로 보고 전체 RT·AT와 푸시 등록(`UserSessionsRevokedEvent`)을 지운다. 단 회전 후 `RT_GRACE`(60초) 안이면 연속 회전으로 보고 체인(최대 5단계)을 따라가 첫 미사용 후계를 반환한다(체인 도중 행이 없으면 이 기기만 401). 후계가 없으면(로그아웃·재로그인으로 삭제) 이 기기만 401이고 폐기하지 않는다.
- 로그아웃은 제시된 RT와 그 후계를 모두 지운다. Redis 장애로 AT를 차단하지 못해도 RT 삭제는 커밋한다.
- 로그아웃·전체 폐기·탈퇴는 `UserSessionsEndedEvent`로 체결 스트림을 닫는다. 로그아웃의 사용자는 RT 행, 없으면 AT의 sub다.
- 다시 로그인하면 요청 쿠키에 실린 RT(와 그 후계)만 지운다. User-Agent는 기기를 구분하지 못해(같은 기종·브라우저) 삭제 조건으로 쓰지 않는다. 쿠키가 없으면 아무것도 지우지 않고, 남은 RT는 쓰지 않으면 `expires_at`에 만료된다. kista-ui 콜백이 쿠키를 넘겨야 한다.
- 로그인 유지는 최대 90일(`TokenConstants.SESSION_MAX`)이다. 회전이 `session_started_at`을 이어받고 `expires_at`과 쿠키 수명을 거기서 자른다.
- 회전 행은 `expires_at`까지 보존한다(재시도·탐지용 — 회전 RT 정리 스케쥴러 없음). 키가 AES 키 파생이라 AES 키를 교체하면 교체 전 회전 RT의 재시도는 이 기기 401이 된다.
