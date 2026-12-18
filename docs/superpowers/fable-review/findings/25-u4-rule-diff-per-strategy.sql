-- U4 규칙 차이 표 — 읽기 전용(SELECT만). 전략·KST 일자마다 곡선 규칙과 지수 규칙이 고른 사이클과 그날 값을 비교한다.
-- 곡선 = 그날까지 스냅샷이 들어온 가장 나중 사이클(값: 종가→평단→0), 지수 = 시작일이 지난 가장 나중 사이클(값: 종가 없으면 NULL=그날 건너뜀).
-- 권고 = 지수 사이클을 쓰되 그 사이클 스냅샷이 아직 없으면 앞 사이클 마지막 값 이월.
-- 근사: 투자금 추가·인출 이력 복원(CapitalLedgerTimeline.restore)과 체인 보정은 넣지 않았다 — "어느 사이클·어느 스냅샷을 쓰나"만 비교한다.
WITH live_strategy AS (
    SELECT s.id AS strategy_id, s.type, a.id AS account_id, a.broker
    FROM trading.strategy s JOIN trading.accounts a ON a.id = s.account_id
    WHERE s.deleted_at IS NULL AND a.deleted_at IS NULL AND a.broker <> 'MOCK'
), cyc AS (
    SELECT c.id, c.strategy_id, c.start_date, c.end_date,
           row_number() OVER (PARTITION BY c.strategy_id ORDER BY c.created_at, c.id) AS ord,
           count(*)     OVER (PARTITION BY c.strategy_id) AS n
    FROM trading.strategy_cycle c JOIN live_strategy ls ON ls.strategy_id = c.strategy_id
), snap AS ( -- KST 일자·사이클별 마지막 스냅샷
    SELECT DISTINCT ON (p.strategy_cycle_id, (p.created_at AT TIME ZONE 'Asia/Seoul')::date)
           p.strategy_cycle_id AS cycle_id, (p.created_at AT TIME ZONE 'Asia/Seoul')::date AS d,
           p.deposit + p.holdings * COALESCE(p.closing_price, p.avg_price, 0) AS v_fallback,
           CASE WHEN p.holdings > 0 AND p.closing_price IS NULL THEN NULL
                ELSE p.deposit + p.holdings * COALESCE(p.closing_price, 0) END AS v_close
    FROM trading.cycle_position p JOIN cyc ON cyc.id = p.strategy_cycle_id
    ORDER BY p.strategy_cycle_id, (p.created_at AT TIME ZONE 'Asia/Seoul')::date, p.created_at DESC, p.id DESC
), first_snap AS (
    SELECT cycle_id, min(d) AS first_d FROM snap GROUP BY cycle_id
), days AS (
    SELECT ls.strategy_id, g::date AS d
    FROM live_strategy ls
    JOIN LATERAL (SELECT min(s.d) AS d0 FROM snap s JOIN cyc ON cyc.id = s.cycle_id WHERE cyc.strategy_id = ls.strategy_id) b ON b.d0 IS NOT NULL
    CROSS JOIN LATERAL generate_series(b.d0, (now() AT TIME ZONE 'Asia/Seoul')::date, interval '1 day') g
), picks AS (
    SELECT dy.strategy_id, dy.d,
           (SELECT c.id FROM cyc c JOIN first_snap f ON f.cycle_id = c.id
             WHERE c.strategy_id = dy.strategy_id AND f.first_d <= dy.d ORDER BY c.ord DESC LIMIT 1) AS curve_cycle,
           (SELECT c.id FROM cyc c WHERE c.strategy_id = dy.strategy_id AND c.start_date <= dy.d
             ORDER BY c.ord DESC LIMIT 1) AS started_cycle
    FROM days dy
), judged AS (
    SELECT p.*, cc.end_date AS curve_end, (cc.ord = cc.n) AS curve_is_last,
           sc.end_date AS started_end, sc.ord AS started_ord,
           EXISTS (SELECT 1 FROM cyc nx WHERE nx.strategy_id = p.strategy_id AND nx.ord = sc.ord + 1
                   AND nx.start_date = sc.end_date) AS contiguous
    FROM picks p LEFT JOIN cyc cc ON cc.id = p.curve_cycle LEFT JOIN cyc sc ON sc.id = p.started_cycle
), ruled AS (
    SELECT j.strategy_id, j.d,
           CASE WHEN j.curve_end IS NOT NULL AND j.curve_is_last AND j.d > j.curve_end THEN NULL -- 후속 없이 끝난 전략: 자산에서 빠짐
                ELSE j.curve_cycle END AS curve_cycle,
           CASE WHEN j.started_cycle IS NULL OR j.started_end IS NULL THEN j.started_cycle
                WHEN j.contiguous THEN CASE WHEN j.d <= j.started_end THEN j.started_cycle END
                ELSE CASE WHEN j.d < j.started_end THEN j.started_cycle END END AS index_cycle,
           j.started_cycle, j.started_ord
    FROM judged j
), valued AS (
    SELECT r.*,
           (SELECT s.v_fallback FROM snap s WHERE s.cycle_id = r.curve_cycle AND s.d <= r.d ORDER BY s.d DESC LIMIT 1) AS curve_value,
           (SELECT s.v_close    FROM snap s WHERE s.cycle_id = r.index_cycle AND s.d <= r.d ORDER BY s.d DESC LIMIT 1) AS index_value,
           COALESCE(
             (SELECT s.v_fallback FROM snap s WHERE s.cycle_id = r.index_cycle AND s.d <= r.d ORDER BY s.d DESC LIMIT 1),
             (SELECT s.v_fallback FROM snap s JOIN cyc pc ON pc.id = s.cycle_id
               WHERE r.index_cycle IS NOT NULL AND pc.strategy_id = r.strategy_id AND pc.ord = r.started_ord - 1 AND s.d <= r.d
               ORDER BY s.d DESC LIMIT 1)) AS recommended_value
    FROM ruled r
)
-- 표 1: 계좌·전략별 요약. cycle_diff_days = 두 규칙이 다른 사이클을 고른 날(NULL=전략이 빠짐 포함)
SELECT ls.account_id, ls.broker, v.strategy_id, ls.type,
       count(*) AS days,
       count(*) FILTER (WHERE v.curve_cycle IS DISTINCT FROM v.index_cycle) AS cycle_diff_days,
       count(*) FILTER (WHERE v.curve_cycle IS DISTINCT FROM v.index_cycle AND v.index_cycle IS NOT NULL AND v.index_value IS NULL) AS index_skipped_days,
       max(abs(COALESCE(v.curve_value, 0) - COALESCE(v.index_value, 0)))
           FILTER (WHERE v.curve_cycle IS DISTINCT FROM v.index_cycle) AS max_abs_value_diff,
       count(*) FILTER (WHERE v.curve_cycle IS DISTINCT FROM v.index_cycle AND v.recommended_value IS DISTINCT FROM v.curve_value) AS rec_differs_from_curve_days,
       min(v.d) FILTER (WHERE v.curve_cycle IS DISTINCT FROM v.index_cycle) AS first_diff_day,
       max(v.d) FILTER (WHERE v.curve_cycle IS DISTINCT FROM v.index_cycle) AS last_diff_day
FROM valued v JOIN live_strategy ls ON ls.strategy_id = v.strategy_id
GROUP BY ls.account_id, ls.broker, v.strategy_id, ls.type
ORDER BY cycle_diff_days DESC, ls.account_id, v.strategy_id;
