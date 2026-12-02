package com.kista;

import com.kista.api.ApiApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.Import;

// com.kista.tradingcore·shared 테스트가 상향 탐색으로 찾는 설정 — ApiApplication 구성을 그대로 쓴다(com.kista는 스캔 대상이 아니라 자기 자신은 빈이 되지 않는다)
@SpringBootConfiguration
@Import(ApiApplication.class)
public class KistaTestApplication {
}
