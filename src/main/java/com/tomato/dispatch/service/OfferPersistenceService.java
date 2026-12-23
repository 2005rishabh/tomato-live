package com.tomato.dispatch.service;

import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.common.exception.ApiException;
import com.tomato.dispatch.dto.AcceptOfferResponse;
import com.tomato.dispatch.offer.DispatchAttemptEntity;
import com.tomato.dispatch.offer.DispatchAttemptRepository;
import com.tomato.dispatch.offer.RiderOfferEntity;
import com.tomato.dispatch.offer.RiderOfferRepository;
import com.tomato.dispatch.offer.RiderOfferStatus;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short transactional persistence boundary for offer creation, expiry, and atomic acceptance.
 *
 * <p>Enforces the non-negotiable lock order invariant across every code path:
 * <strong>lock order first, rider second</strong>. Never performs Redis or external I/O.
 */
@Service
public class OfferPersistenceService {

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final RiderOfferRepository offerRepository;
    private final DispatchAttemptRepository attemptRepository;

    public OfferPersistenceService(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            RiderOfferRepository offerRepository,
            DispatchAttemptRepository attemptRepository
    ) {
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository must not be null");
        this.riderRepository = Objects.requireNonNull(riderRepository, "riderRepository must not be null");
        this.offerRepository = Objects.requireNonNull(offerRepository, "offerRepository must not be null");
        this.attemptRepository = Objects.requireNonNull(attemptRepository, "attemptRepository must not be null");
    }

    @Transactional
    public Optional<RiderOfferEntity> createOfferIfDispatchable(
            UUID orderId,
            UUID candidateRiderId,
            long offerTimeoutSeconds,
            Instant now
    ) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getRiderId() != null) {
            return Optional.empty();
        }

        List<RiderOfferEntity> pendingOffers =
                offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING);
        for (RiderOfferEntity pending : pendingOffers) {
            if (!pending.isExpiredAt(now)) {
                // Idempotent: an active unexpired offer already exists for this order.
                return Optional.empty();
            }
            pending.expire(now);
            offerRepository.save(pending);
        }

        int attemptNumber = attemptRepository.countByOrderId(orderId) + 1;
        if (candidateRiderId == null) {
            attemptRepository.save(new DispatchAttemptEntity(
                    UUID.randomUUID(), orderId, null, attemptNumber, "NO_CANDIDATE", now));
            return Optional.empty();
        }

        // Round number increments whenever a rider is re-offered after prior offers.
        List<RiderOfferEntity> history = offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId);
        int priorOffersForRider = (int) history.stream()
                .filter(offer -> candidateRiderId.equals(offer.getRiderId()))
                .count();
        int roundNumber = priorOffersForRider + 1;

        RiderOfferEntity offer = new RiderOfferEntity(
                UUID.randomUUID(),
                orderId,
                candidateRiderId,
                RiderOfferStatus.PENDING,
                now.plusSeconds(offerTimeoutSeconds),
                roundNumber,
                now
        );
        RiderOfferEntity savedOffer = offerRepository.save(offer);
        attemptRepository.save(new DispatchAttemptEntity(
                UUID.randomUUID(), orderId, candidateRiderId, attemptNumber, "OFFERED", now));
        return Optional.of(savedOffer);
    }

    @Transactional
    public Optional<UUID> expireOfferIfPending(UUID offerId, Instant now) {
        RiderOfferEntity offer = offerRepository.findById(offerId).orElse(null);
        if (offer == null || offer.getStatus() != RiderOfferStatus.PENDING || !offer.isExpiredAt(now)) {
            return Optional.empty();
        }
        offer.expire(now);
        offerRepository.save(offer);
        return Optional.of(offer.getOrderId());
    }

    /**
     * Atomically accepts a PENDING offer.
     *
     * <p>Lock order invariant: <strong>order row FIRST, rider row SECOND</strong>.
     */
    @Transactional
    public AcceptOfferResponse acceptOfferAtomically(
            UUID orderId,
            UUID riderId,
            UUID offerId,
            Instant now
    ) {
        // 1. Lock ORDER first.
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

        // 2. Lock RIDER second.
        RiderEntity rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Rider not found"));

        RiderOfferEntity offer = offerRepository.findById(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Offer not found"));

        if (!offer.getOrderId().equals(orderId) || !offer.getRiderId().equals(riderId)) {
            throw new ApiException(HttpStatus.CONFLICT, "Offer does not belong to this order and rider");
        }
        if (offer.getStatus() != RiderOfferStatus.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "Offer is no longer pending");
        }
        // Consistent boundary rule per CONTRACT.md: valid strictly when now < expires_at.
        if (offer.isExpiredAt(now)) {
            throw new ApiException(HttpStatus.CONFLICT, "Offer has expired");
        }
        if (order.getStatus() != OrderStatus.READY) {
            throw new ApiException(HttpStatus.CONFLICT, "Order is not ready for rider assignment");
        }
        if (order.getRiderId() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "Order is already assigned to another rider");
        }
        if (rider.getActiveOrders() >= rider.getCapacity()) {
            throw new ApiException(HttpStatus.CONFLICT, "Rider is at capacity");
        }

        order.assignRider(riderId, now);
        offer.accept(now);
        rider.incrementActiveOrders();

        // Supersede any other simultaneous pending offers for this order.
        List<RiderOfferEntity> otherPending = offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING);
        for (RiderOfferEntity other : otherPending) {
            if (!other.getId().equals(offerId)) {
                other.supersede(now);
                offerRepository.save(other);
            }
        }

        orderRepository.save(order);
        offerRepository.save(offer);
        riderRepository.save(rider);

        return new AcceptOfferResponse(
                offer.getId().toString(),
                order.getId().toString(),
                rider.getId().toString(),
                offer.getStatus().name()
        );
    }
}
