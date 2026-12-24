package com.kista.api.user.adapter.out.persistence.user;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

interface UserConsentJpaRepository extends JpaRepository<UserConsentEntity, UUID> {
    List<UserConsentEntity> findByUserId(UUID userId);

    @Modifying
    @Query("DELETE FROM UserConsentEntity c WHERE c.userId = :userId")
    void deleteByUserId(@Param("userId") UUID userId);
}
