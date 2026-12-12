-- VR 램프 시계를 사이클마다 보관한다 — 사이클 시작 시점의 "일정상 경과 주수"(최초 사이클 0).
-- 롤오버는 이전 값 + 주기(intervalWeeks)로 이어 가므로, 휴장으로 롤오버를 며칠 앞당긴 일이 쌓여도 램프 주수가 한 주 덜 세지지 않는다.
-- expand 단계: nullable로 추가한다. 직전 이미지(다른 role)가 배포 사이에 만드는 사이클은 NULL로 남고, 코드는 NULL이면 옛 계산(최초 시작일부터 일수 반올림)으로 대신한다.

-- 컬럼 순서 규칙 예외: ADD COLUMN은 항상 맨 뒤(updated_at 뒤)다 — V10·V12와 같은 수용 예외(테이블 재생성은 두 role 동시 배포가 필요해 피한다)
ALTER TABLE trading.strategy_cycle_vr ADD COLUMN ramp_weeks INTEGER;
ALTER TABLE trading.strategy_cycle_vr ADD CONSTRAINT strategy_cycle_vr_ramp_weeks_check CHECK (ramp_weeks >= 0);

-- 백필: 전략별로 사이클을 시작일 순으로 따라가며 계산한다.
--   최초 사이클 = 0
--   정기 롤오버 = 이전 값 + 이전 사이클 버전의 interval_weeks
--     판정: 시작일이 이전 사이클 due일(이전 시작일 + 그 버전 주기)부터 6일 전 ~ due일 안이고,
--           이전 사이클과 같은 버전이거나, 새 버전이 이 사이클이 열리기 1분 넘게 전에 발급됐다.
--     롤오버는 due일(휴장이면 직전 거래일)을 새 사이클 시작일로 쓰므로 due일보다 늦지 않고, 휴장 당김은 한 번에 6일을 넘지 않는다.
--     버전이 바뀐 것만으로는 재설정 사이클로 보지 않는다 — 투자금 조정 통일 뒤에는 시작 후 재설정이 버전만 새로 내고(사이클을 열지 않음)
--     다음 정기 롤오버가 그 새 버전으로 사이클을 연다. 이때 버전은 롤오버 배치보다 먼저(분·일 단위) 발급돼 있다.
--     반대로 통일 전 운영 중 재설정·VR 투자금 추가·인출은 새 버전과 오늘 시작 새 사이클을 한 트랜잭션에서 수 ms 차이로 만든다 —
--     창 안(due 6일 전 ~ due일, 1주 주기면 사이클 전체)에 열렸어도 정기 롤오버가 아니다.
--   그 밖의 사이클(통일 전 운영 중 재설정·자본 조정이 당일 연 사이클) = 최초 시작일부터 실제 경과 주수(내림), 이전 값보다 작아지지 않게
WITH RECURSIVE ordered AS (
    SELECT sc.id, sc.strategy_id, sc.strategy_version_id, sc.start_date, v.interval_weeks,
           (sv.created_at < sc.created_at - INTERVAL '1 minute') AS version_issued_before_cycle,
           ROW_NUMBER() OVER (PARTITION BY sc.strategy_id ORDER BY sc.start_date, sc.created_at, sc.id) AS rn,
           FIRST_VALUE(sc.start_date) OVER (PARTITION BY sc.strategy_id ORDER BY sc.start_date, sc.created_at, sc.id) AS first_start
    FROM trading.strategy_cycle sc
    JOIN trading.strategy_cycle_vr cv ON cv.strategy_cycle_id = sc.id
    JOIN trading.strategy_version sv ON sv.id = sc.strategy_version_id
    LEFT JOIN trading.strategy_vr_version v ON v.strategy_version_id = sc.strategy_version_id
),
walk AS (
    SELECT o.id, o.strategy_id, o.strategy_version_id, o.start_date, o.interval_weeks, o.first_start, o.rn, 0 AS ramp_weeks
    FROM ordered o
    WHERE o.rn = 1
    UNION ALL
    SELECT o.id, o.strategy_id, o.strategy_version_id, o.start_date, o.interval_weeks, o.first_start, o.rn,
           CASE
               WHEN w.interval_weeks IS NOT NULL
                    AND o.start_date BETWEEN w.start_date + (w.interval_weeks * 7 - 6) AND w.start_date + w.interval_weeks * 7
                    AND (o.strategy_version_id = w.strategy_version_id OR o.version_issued_before_cycle)
                   THEN w.ramp_weeks + w.interval_weeks
               ELSE GREATEST(w.ramp_weeks, (o.start_date - o.first_start) / 7)
           END
    FROM walk w
    JOIN ordered o ON o.strategy_id = w.strategy_id AND o.rn = w.rn + 1
)
UPDATE trading.strategy_cycle_vr cv
SET ramp_weeks = walk.ramp_weeks
FROM walk
WHERE cv.strategy_cycle_id = walk.id;
