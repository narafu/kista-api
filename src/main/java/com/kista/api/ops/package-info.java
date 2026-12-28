// 운영: 관리자 조회·정정·런타임 설정·감사·오류 로그 — R3에서 admin에서 이동
@org.springframework.modulith.ApplicationModule(
    id = "ops",
    allowedDependencies = {
        "account :: api",
        "benchmark :: api",
        "broker :: api",
        "notify :: api", // 화면 오류 리포트 한도 도달 관리자 알림
        "privacy :: api",
        "trading :: api",
        "user :: api",
        "user :: events",
        "contract",
        "kernel",
        "platform"
    }
)
package com.kista.api.ops;
