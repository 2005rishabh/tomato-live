package com.tomato.payment.service;

import com.tomato.common.exception.ApiException;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.PaymentStatus;
import com.tomato.payment.dto.PaymentWebhookResponse;
import com.tomato.payment.dto.ValidatedPaymentEvent;
import com.tomato.payment.entity.PaymentEntity;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.WebhookEventRepository;
import com.tomato.payment.signature.WebhookSignatureVerifier;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handles signed payment webhooks end-to-end:
 * <ol>
 *   <li>Verify {@code X-Signature} HMAC-SHA256 and timestamp window against verbatim raw bytes.</li>
 *   <li>Parse and validate event type, order UUID, and exact {@link java.math.BigDecimal} amount.</li>
 *   <li>Atomically claim {@code provider_event_id} in {@code webhook_events} under {@code uq_webhook_provider_event}.</li>
 *   <li>Lock the order row, verify exact amount against server-side total, and mark PAID + record payment once.</li>
 * </ol>
 */
@Service
public class PaymentWebhookService {

    private final WebhookSignatureVerifier signatureVerifier;
    private final PaymentWebhookValidator webhookValidator;
    private final WebhookEventRepository webhookEventRepository;
    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;

    public PaymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            PaymentWebhookValidator webhookValidator,
            WebhookEventRepository webhookEventRepository,
            PaymentRepository paymentRepository,
            OrderRepository orderRepository
    ) {
        this.signatureVerifier = signatureVerifier;
        this.webhookValidator = webhookValidator;
        this.webhookEventRepository = webhookEventRepository;
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
    }

    @Transactional
    public PaymentWebhookResponse handleWebhook(byte[] rawBody, String signatureHeader) {
        // Verify HMAC against verbatim raw bytes BEFORE parsing JSON or touching the database.
        signatureVerifier.verify(rawBody, signatureHeader);

        ValidatedPaymentEvent event = webhookValidator.parseAndValidate(rawBody);
        Instant now = Instant.now();

        // Atomic replay-protection claim. Any subsequent validation failure (404/400) throws
        // ApiException (RuntimeException), rolling back this insert automatically.
        Optional<UUID> claimed = webhookEventRepository.claim(
                UUID.randomUUID(), event.eventId(), event.eventType(), now);
        if (claimed.isEmpty()) {
            return new PaymentWebhookResponse("duplicate");
        }

        // Lock order row (lock order invariant: order -> rider; no rider lock needed here).
        OrderEntity order = orderRepository.findByIdForUpdate(event.orderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

        webhookValidator.validateAmountMatchesOrder(event.amount(), order.getTotal());

        // Defense in depth: if another distinct event ID already paid this order, do not double-charge.
        if (order.getPaymentStatus() == PaymentStatus.PAID) {
            return new PaymentWebhookResponse("already_paid");
        }

        order.markPaid(now);
        orderRepository.save(order);

        PaymentEntity payment = new PaymentEntity(
                UUID.randomUUID(),
                order.getId(),
                event.amount(),
                PaymentStatus.PAID,
                event.eventId(),
                now
        );
        paymentRepository.save(payment);

        return new PaymentWebhookResponse("processed");
    }
}
