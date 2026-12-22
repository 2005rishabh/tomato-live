package com.tomato.actor.repository;

import com.tomato.actor.entity.RestaurantEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RestaurantRepository extends JpaRepository<RestaurantEntity, UUID> {

    Optional<RestaurantEntity> findByUserId(UUID userId);
}
