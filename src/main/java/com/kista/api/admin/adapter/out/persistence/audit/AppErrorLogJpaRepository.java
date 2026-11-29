package com.kista.api.admin.adapter.out.persistence.audit;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface AppErrorLogJpaRepository extends JpaRepository<AppErrorLogEntity, UUID> {
}
