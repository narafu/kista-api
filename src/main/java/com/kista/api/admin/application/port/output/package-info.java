// admin 모듈의 공개 계약 일부 — *Port 접미사 출력 포트. "port" 이름으로 공개된다.
// AuditLogPort/AppErrorLogPort/RuntimeSettingsPort(root 소유 설정 영속화). 매매 정책은 TradingPolicyService 직접 호출.
@org.springframework.modulith.NamedInterface("port")
package com.kista.api.admin.application.port.output;
