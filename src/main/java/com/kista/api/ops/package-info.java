// 운영: 관리자 조회·정정·런타임 설정·감사·오류 로그·텔레그램 봇 — R3에서 admin에서 이동
@org.springframework.modulith.ApplicationModule(
    id = "ops",
    allowedDependencies = {
        "account :: api",
        "benchmark :: api",
        "broker :: api",
        "privacy :: api",
        "stats :: api",
        "trading :: api",
        "user :: api",
        "user :: events",
        "contract",
        "kernel",
        "platform"
    }
)
package com.kista.api.ops;
