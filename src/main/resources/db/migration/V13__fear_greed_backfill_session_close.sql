-- CNN 공포탐욕 백필 행(2026-06-22 수집, 장 날짜당 1행·KST 00:00 저장)을 "해당 미국 장 마감 시각(16:00 New York)"으로 옮긴다.
-- 2025-09-27 이후 저장분은 하루 늦게 저장돼 있어(토요일 행 존재·월요일 행 누락, 사용자 로컬 확인 2026-12-15) 하루 당긴 장 날짜를 쓰고, 그 이전 저장분은 저장 날짜가 장 날짜다.
-- 마감 시각으로 옮기면 실수집 행(KST 다음 날 아침 수집)과 같은 규칙으로 "직전 장 마감 값"이 되어 DCA 백테스트가 한 규칙으로 장 날짜를 매핑한다.
-- 경계(2025-09-26 저장분과 2025-09-27 저장분)처럼 보정 뒤 장 날짜가 겹치면 먼저 저장된(보정 없는) 행만 남기고 나머지를 지운다.
-- 새 시각(KST 05:00/06:00)은 기존 백필 시각(KST 00:00)과 겹치지 않아 한 문장 UPDATE에서 유니크(source, snapshot_date) 중간 충돌이 없다.
-- 데이터 보정만(스키마 형태 불변)이라 구 이미지와 호환. 차트는 백필 구간 값이 KST 다음 날 날짜에 보인다(실수집 구간과 같은 표시).
CREATE TEMP TABLE fear_greed_backfill_fix ON COMMIT DROP AS
SELECT id,
       snapshot_date,
       CASE
           WHEN snapshot_date >= TIMESTAMPTZ '2025-09-27 00:00:00+09'
               THEN (snapshot_date AT TIME ZONE 'Asia/Seoul')::date - 1
           ELSE (snapshot_date AT TIME ZONE 'Asia/Seoul')::date
       END AS us_date
FROM kista_ref.fear_greed_snapshots
WHERE source = 'CNN'
  AND snapshot_date < TIMESTAMPTZ '2026-06-20 00:00:00+09'
  AND (created_at AT TIME ZONE 'Asia/Seoul')::date = DATE '2026-06-22'
  AND (snapshot_date AT TIME ZONE 'Asia/Seoul')::time = TIME '00:00';

-- 같은 장 날짜의 뒤 행(보정으로 앞당겨진 행)을 지운다
DELETE FROM kista_ref.fear_greed_snapshots s
USING (SELECT id,
              ROW_NUMBER() OVER (PARTITION BY us_date ORDER BY snapshot_date) AS rn
       FROM fear_greed_backfill_fix) d
WHERE s.id = d.id
  AND d.rn > 1;

UPDATE kista_ref.fear_greed_snapshots s
SET snapshot_date = (f.us_date + TIME '16:00') AT TIME ZONE 'America/New_York'
FROM fear_greed_backfill_fix f
WHERE s.id = f.id;
