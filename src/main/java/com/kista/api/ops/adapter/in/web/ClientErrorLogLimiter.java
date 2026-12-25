package com.kista.api.ops.adapter.in.web;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

// 익명 오류 리포트의 저장 한도 — 매매와 같은 DB를 쓰므로 전체 건수로 묶는다.
// IP별로 나누지 않는다: 정상 리포트도 kista-ui 서버를 거쳐 한 주소에서 온다
// ponytail: 프로세스 메모리 카운터라 재기동하면 0부터 센다. kista-web이 여러 대로 늘면 Redis로 옮긴다
@Slf4j
@RequiredArgsConstructor
class ClientErrorLogLimiter {

    private static final int MAX_PER_MINUTE = 60;
    private static final int MAX_PER_DAY = 2_000; // 분당 한도만으로는 하루 8만 건까지 쌓인다(지우는 작업이 없는 테이블)

    private final Clock clock; // 분·일(KST) 경계 판정

    private LocalDateTime minute = LocalDateTime.MIN; // 지금 세고 있는 분
    private int minuteCount;                          // 이번 분 저장 건수
    private int dayCount;                             // 오늘 저장 건수
    private boolean warned;                           // 이번 분에 경고를 남겼는지
    private boolean dayLimitReported;                 // 오늘 하루 한도 도달을 알렸는지

    enum Decision {
        SAVE,              // 저장한다
        DROP,              // 한도를 넘어 버린다
        DROP_AND_ALERT     // 하루 한도 때문에 처음 버린다 — 자정까지 저장이 멈추므로 관리자에게 알린다
    }

    // 저장 여부 판정. 한도를 넘으면 분당 한 번만 경고를 남긴다
    synchronized Decision tryAcquire() {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES);
        if (!now.equals(minute)) {
            if (!now.toLocalDate().equals(minute.toLocalDate())) {
                dayCount = 0;
                dayLimitReported = false;
            }
            minute = now;
            minuteCount = 0;
            warned = false;
        }
        if (minuteCount < MAX_PER_MINUTE && dayCount < MAX_PER_DAY) {
            minuteCount++;
            dayCount++;
            return Decision.SAVE;
        }
        if (!warned) {
            warned = true;
            log.warn("[client-errors] 저장 한도를 넘어 리포트를 버립니다: 이번 분 {}건, 오늘 {}건 저장됨", minuteCount, dayCount);
        }
        // 분당 한도는 1분 뒤 풀리므로 알리지 않는다
        if (dayCount >= MAX_PER_DAY && !dayLimitReported) {
            dayLimitReported = true;
            return Decision.DROP_AND_ALERT;
        }
        return Decision.DROP;
    }
}
