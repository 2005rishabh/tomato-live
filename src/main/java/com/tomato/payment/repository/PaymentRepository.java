package com.tomato.payment.repository;

import com.tomato.order.state.PaymentStatus;
import com.tomato.payment.entity.PaymentEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<PaymentEntity, UUID> {

    Optional<PaymentEntity> findByProviderReference(String providerReference);

    boolean existsByOrderIdAndStatus(UUID orderId, PaymentStatus status);
}
