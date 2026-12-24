package com.kista.api.user.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

// user 모듈 @ConfigurationProperties 활성화 — ADMIN seed 목록, 약관 버전
@Configuration
@EnableConfigurationProperties({AdminBootstrapProperties.class, TermsProperties.class})
class AdminConfig {}
