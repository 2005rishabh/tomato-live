package com.tomato.dispatch.offer;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DispatchAttemptRepository extends JpaRepository<DispatchAttemptEntity, UUID> {

    int countByOrderId(UUID orderId);

    List<DispatchAttemptEntity> findByOrderIdOrderByAttemptNumberAsc(UUID orderId);
}
