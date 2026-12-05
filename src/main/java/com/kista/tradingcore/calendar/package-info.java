// calendar 애그리게이트(미국 시장 휴장일·거래일 계산) 모듈 — domain.model·application.port.output·SessionTradeDates(api)만 공개 계약, 나머지 service·adapter는 internal.
// trading의 유일한 market 계열 의존이 이 모듈로 좁혀진다("port" NamedInterface).
@org.springframework.modulith.ApplicationModule(id = "calendar")
package com.kista.tradingcore.calendar;
