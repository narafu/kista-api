// benchmark 애그리게이트(주택/ETF 벤치마크 비교·KB Land/Alpaca 지수 시세 수집) 모듈 — 2026-09-30 root `stats`에서 개명
// 계좌·Toss 통계·백테스트·포트폴리오는 trading-core `stats` 소유.
// 타입 단위 "api"(스케쥴러 3종·app/ops가 쓰는 enum)와 "events"(application.event)만 공개 계약, application.service·나머지 adapter는 internal.
@org.springframework.modulith.ApplicationModule(
    id = "benchmark",
    allowedDependencies = {
        "broker :: api",
        "notify :: api",
        "stats :: api",
        "trading :: api",
        "contract",
        "kernel",
        "platform"
    }
)
package com.kista.api.benchmark;
