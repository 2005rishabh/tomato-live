package com.tomato.order.repository;

import com.tomato.order.entity.OrderEventEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderEventRepository extends JpaRepository<OrderEventEntity, UUID> {

    List<OrderEventEntity> findByOrderIdOrderByCreatedAtAsc(UUID orderId);
}
