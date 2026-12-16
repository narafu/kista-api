package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.time.TimeZones;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// deploy/server/trading-windows(kista-infra 배포 가드가 읽는 매매 보호 시각 창)가 개장·마감 배치 시각을 덮는지 고정한다.
// 창이 스케쥴러를 못 따라가면 infra 배포(postgres·redis 재생성)가 진행 중 배치의 DB 연결을 끊는다 — 2026-12 분석에서
// 개장 cron이 22:00으로 바뀌었는데 infra 가드는 22:20부터 막던 어긋남을 찾았다. 창 형식은 kista-infra trading-guard.sh와 같다
class TradingWindowsFileTest {

    private static final Path WINDOWS_FILE = Path.of("deploy/server/trading-windows");
    private static final Pattern LINE = Pattern.compile("^([1-7])-([1-7]) (\\d{2})(\\d{2})-(\\d{2})(\\d{2}) (\\S.*)$");
    private static final Duration GUARD_LEAD = Duration.ofMinutes(10); // infra 가드 관례: 배치 기동 10분 전부터 막는다
    private static final LocalTime REGULAR_OPEN_NY = LocalTime.of(9, 30);
    private static final LocalTime REGULAR_CLOSE_NY = LocalTime.of(16, 0);
    private static final LocalTime EARLY_CLOSE_NY = LocalTime.of(13, 0); // 독립기념일 전날·추수감사절 다음 날·성탄 전야
    // DST(EDT)와 비DST(EST) 주 하나씩 — 같은 NY 시각이 KST로 한 시간씩 달라진다
    private static final List<LocalDate> SAMPLE_WEEK_MONDAYS = List.of(LocalDate.of(2026, 7, 6), LocalDate.of(2026, 1, 12));

    private record Window(int fromDow, int toDow, LocalTime start, LocalTime end, String name) {
        boolean covers(DayOfWeek dow, LocalTime from, LocalTime to) {
            int d = dow.getValue();
            return fromDow <= d && d <= toDow && !from.isBefore(start) && !to.isAfter(end);
        }
    }

    @Test
    void 모든_줄이_infra_가드가_읽는_형식이다() throws IOException {
        List<String> lines = contentLines();
        assertThat(lines).isNotEmpty();
        assertThat(lines).allSatisfy(line -> assertThat(parse(line)).as(line).isNotNull());
    }

    @Test
    void 개장_배치_발화_10분_전부터_정규장_개장_10분_뒤까지_덮는다() throws Exception {
        CronExpression cron = CronExpression.parse(cronOf("run"));
        for (LocalDate monday : SAMPLE_WEEK_MONDAYS) {
            ZonedDateTime fire = cron.next(monday.atStartOfDay(TimeZones.KST).minusSeconds(1));
            int fires = 0;
            while (fire.isBefore(monday.plusDays(7).atStartOfDay(TimeZones.KST))) {
                LocalDate nyDate = fire.withZoneSameInstant(TimeZones.NY).toLocalDate();
                ZonedDateTime openKst = nyDate.atTime(REGULAR_OPEN_NY).atZone(TimeZones.NY).withZoneSameInstant(TimeZones.KST);
                assertCovered("개장 " + fire, fire.minus(GUARD_LEAD), openKst.plus(GUARD_LEAD));
                fires++;
                fire = cron.next(fire);
            }
            assertThat(fires).as("주당 개장 발화 수").isEqualTo(5);
        }
    }

    @Test
    void 마감_접수_10분_전부터_보류_리포트_재시도_허용_시점까지_덮는다_조기_마감_포함() {
        for (LocalDate monday : SAMPLE_WEEK_MONDAYS) {
            for (int i = 0; i < 5; i++) {
                LocalDate nyDate = monday.plusDays(i);
                for (LocalTime close : List.of(REGULAR_CLOSE_NY, EARLY_CLOSE_NY)) {
                    ZonedDateTime closeKst = nyDate.atTime(close).atZone(TimeZones.NY).withZoneSameInstant(TimeZones.KST);
                    // 접수(마감 30분 전) ~ 보류 리포트 재시도가 허용되는 시점(closeAt + REPORT_RETRY_AFTER, 리포트 +20분·확정 종가 재조회 +10분 뒤).
                    // 재시도 자체는 이 시점 뒤 매시 :05에 reconcile이 예약해 돈다(비DST 정규장이면 07:05 — 창 밖). 거기서 실패하면
                    // 다음 시각에 다시 시도하므로 데이터 손실은 없고, 재시도는 매시간 끝없이 이어질 수 있어 창을 늘려 덮지 않는다
                    assertCovered("마감 " + closeKst,
                            closeKst.minus(TradingCloseScheduler.ORDER_MARGIN).minus(GUARD_LEAD),
                            closeKst.plus(TradingCloseScheduler.REPORT_RETRY_AFTER));
                }
            }
        }
    }

    @Test
    void 개장_cron은_CRON_TIME과_같다() throws Exception {
        ZonedDateTime fire = CronExpression.parse(cronOf("run")).next(LocalDate.of(2026, 7, 6).atStartOfDay(TimeZones.KST));
        assertThat(fire.toLocalTime()).isEqualTo(TradingOpenScheduler.CRON_TIME);
    }

    private static void assertCovered(String what, ZonedDateTime from, ZonedDateTime to) {
        assertThat(from.toLocalDate()).as(what + " — 자정을 넘는 구간은 창을 두 줄로 나눠 검사해야 한다").isEqualTo(to.toLocalDate());
        List<Window> windows = windows();
        assertThat(windows.stream().anyMatch(w -> w.covers(from.getDayOfWeek(), from.toLocalTime(), to.toLocalTime())))
                .as("%s: %s %s~%s 를 덮는 창 없음 — %s", what, from.getDayOfWeek(), from.toLocalTime(), to.toLocalTime(), WINDOWS_FILE)
                .isTrue();
    }

    private static String cronOf(String method) throws NoSuchMethodException {
        return TradingOpenScheduler.class.getMethod(method).getAnnotation(Scheduled.class).cron();
    }

    private static List<Window> windows() {
        try {
            List<Window> result = new ArrayList<>();
            for (String line : contentLines()) result.add(parse(line));
            return result;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> contentLines() throws IOException {
        try (Stream<String> lines = Files.lines(WINDOWS_FILE)) {
            return lines.map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("#")).toList();
        }
    }

    // trading-guard.sh와 같은 규칙: 요일 시작 ≤ 끝, 시각 00:00~23:59, 시작 ≤ 끝
    private static Window parse(String line) {
        Matcher m = LINE.matcher(line);
        if (!m.matches()) return null;
        int fromDow = Integer.parseInt(m.group(1)), toDow = Integer.parseInt(m.group(2));
        int sh = Integer.parseInt(m.group(3)), sm = Integer.parseInt(m.group(4));
        int eh = Integer.parseInt(m.group(5)), em = Integer.parseInt(m.group(6));
        if (fromDow > toDow || sh > 23 || eh > 23 || sm > 59 || em > 59) return null;
        LocalTime start = LocalTime.of(sh, sm), end = LocalTime.of(eh, em);
        return start.isAfter(end) ? null : new Window(fromDow, toDow, start, end, m.group(7));
    }
}
