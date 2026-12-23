package com.tomato.payment.service;

import com.tomato.common.exception.ApiException;
import com.tomato.payment.dto.ValidatedPaymentEvent;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Parses and validates signed payment webhook payloads after signature verification.
 * Always compares monetary values with {@link BigDecimal#compareTo(BigDecimal)}, never {@code double}.
 */
@Component
public class PaymentWebhookValidator {

    public static final String SUPPORTED_EVENT_TYPE = "payment.succeeded";

    private final ObjectMapper objectMapper;

    public PaymentWebhookValidator(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    public ValidatedPaymentEvent parseAndValidate(byte[] rawBody) {
        Objects.requireNonNull(rawBody, "rawBody must not be null");

        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (JacksonException ex) {
            throw badRequest("Malformed webhook JSON payload");
        }

        if (root == null || !root.isObject()) {
            throw badRequest("Webhook payload must be a JSON object");
        }

        String eventId = requireNonBlankString(root, "id", "Webhook event id is required");
        String eventType = requireNonBlankString(root, "type", "Webhook event type is required");
        if (!SUPPORTED_EVENT_TYPE.equals(eventType)) {
            throw badRequest("Unsupported webhook event type: " + eventType);
        }

        JsonNode dataNode = root.get("data");
        if (dataNode == null || !dataNode.isObject()) {
            throw badRequest("Webhook data object is required");
        }

        String orderIdRaw = requireNonBlankString(dataNode, "order_id", "Webhook data.order_id is required");
        UUID orderId = parseOrderId(orderIdRaw);

        JsonNode amountNode = dataNode.get("amount");
        if (amountNode == null || !amountNode.isNumber()) {
            throw badRequest("Webhook data.amount must be a JSON number");
        }
        BigDecimal amount = amountNode.decimalValue();
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw badRequest("Webhook data.amount must be greater than zero");
        }

        return new ValidatedPaymentEvent(eventId.trim(), eventType, orderId, amount);
    }

    public void validateAmountMatchesOrder(BigDecimal webhookAmount, BigDecimal orderTotal) {
        Objects.requireNonNull(webhookAmount, "webhookAmount must not be null");
        Objects.requireNonNull(orderTotal, "orderTotal must not be null");

        if (webhookAmount.compareTo(orderTotal) != 0) {
            throw badRequest("Webhook payment amount does not match order total");
        }
    }

    private String requireNonBlankString(JsonNode parent, String fieldName, String message) {
        JsonNode node = parent.get(fieldName);
        if (node == null || !node.isString()) {
            throw badRequest(message);
        }
        String value = node.asString();
        if (value == null || value.isBlank()) {
            throw badRequest(message);
        }
        return value;
    }

    private UUID parseOrderId(String rawOrderId) {
        try {
            return UUID.fromString(rawOrderId.trim());
        } catch (IllegalArgumentException ex) {
            throw badRequest("Webhook data.order_id must be a valid UUID");
        }
    }

    private static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, message);
    }
}
