// finance 영속 어댑터 — Entity·*JpaRepository는 package-private, *PersistenceAdapter가 포트를 구현한다.
// nullable 선택 필터("값이 null이면 조건 무시")는 네이티브 쿼리 + CAST(:p AS 타입)로 쓴다. 이유:
// HQL "(:p IS NULL OR ...)"는 PostgreSQL이 IS NULL 자리 바인드 파라미터의 타입을 추론하지 못해
// "could not determine data type of parameter"로 실패하고, HQL CAST(:p AS date)로 우회하면 Hibernate가 그 파라미터를
// bytea로 바인딩해 "cannot cast type bytea to date"로 실패한다. 네이티브 쿼리에서는 JDBC가 LocalDate·UUID를 곧바로 바인딩한다.
// 조건 조합이 많은 조회(거래 keyset 페이지)는 FinanceTransactionPersistenceAdapter.findPage처럼 값이 있는 조건만 WHERE에 붙인다.
package com.kista.api.finance.adapter.out.persistence;
