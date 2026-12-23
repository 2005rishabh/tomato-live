package com.tomato.dispatch.offer;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RiderOfferRepository extends JpaRepository<RiderOfferEntity, UUID> {

    List<RiderOfferEntity> findByRiderIdAndStatusAndExpiresAtAfterOrderByCreatedAtAsc(
            UUID riderId, RiderOfferStatus status, Instant now);

    List<RiderOfferEntity> findByOrderIdAndStatus(UUID orderId, RiderOfferStatus status);

    List<RiderOfferEntity> findByOrderIdOrderByCreatedAtAsc(UUID orderId);

    List<RiderOfferEntity> findByStatusAndExpiresAtLessThanEqual(RiderOfferStatus status, Instant now);
}
