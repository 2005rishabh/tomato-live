package com.tomato.support.classifier;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderDelayAssessmentRepository extends JpaRepository<OrderDelayAssessmentEntity, UUID> {

    List<OrderDelayAssessmentEntity> findByOrderIdOrderByClassifiedAtDesc(UUID orderId);
}
