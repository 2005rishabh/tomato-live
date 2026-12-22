package com.tomato.actor.repository;

import com.tomato.actor.entity.RiderEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RiderRepository extends JpaRepository<RiderEntity, UUID> {

    Optional<RiderEntity> findByUserId(UUID userId);
}
