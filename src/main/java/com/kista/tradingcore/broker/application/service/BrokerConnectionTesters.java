package com.kista.tradingcore.broker.application.service;

import com.kista.tradingcore.broker.application.port.output.BrokerConnectionTestPort;
import com.kista.shared.kernel.Broker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

// 증권사별 연결테스트 포트 라우터 — supports()로 Map 빌드, broker enum으로 조회
@Slf4j
@Component
@NamedInterface("api")
public class BrokerConnectionTesters {

    private final Map<Broker, BrokerConnectionTestPort> testers;

    BrokerConnectionTesters(List<BrokerConnectionTestPort> list) {
        testers = list.stream().collect(Collectors.toMap(BrokerConnectionTestPort::supports, t -> t));
        log.info("BrokerConnectionTesters 초기화: {}", testers.keySet());
    }

    // 미지원 증권사면 IllegalArgumentException → ProblemDetailExceptionHandler 400
    public BrokerConnectionTestPort of(Broker broker) {
        return Optional.ofNullable(testers.get(broker))
                .orElseThrow(() -> new IllegalArgumentException("지원하지 않는 증권사입니다."));
    }
}
