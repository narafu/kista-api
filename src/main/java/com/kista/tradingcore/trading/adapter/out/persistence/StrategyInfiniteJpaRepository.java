package com.kista.tradingcore.trading.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

// strategy_infinite_version — 읽기는 부모 컬럼으로 옮겼다. 직전 이미지 롤백용 쓰기만 남고 contract 배포에서 지운다
interface StrategyInfiniteJpaRepository extends JpaRepository<StrategyInfiniteEntity, UUID> {
}
