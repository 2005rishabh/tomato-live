package com.tomato.support.gemini;

import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.support.classifier.DelayEvidenceService;
import com.tomato.support.tools.OrderSupportTools;
import com.tomato.tracking.service.OrderTrackingService;
import com.tomato.tracking.sse.TrackingSnapshot;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GeminiRestClientTest {

    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent";

    @Test
    void executesAllowlistedToolCallLoopAndReturnsGroundedAnswer() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiProperties props = new GeminiProperties("test-key", "gemini-3.5-flash-lite",
                "https://generativelanguage.googleapis.com", 5, 4);
        GeminiRestClient client = new GeminiRestClient(props, builder.build(), new ObjectMapper());

        // Turn 1: Gemini requests getOrderDetails.
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"getOrderDetails","args":{}}}]}}]}
                        """, MediaType.APPLICATION_JSON));

        // Turn 2: Gemini returns final grounded answer after receiving tool result.
        server.expect(requestTo(ENDPOINT))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"candidates":[{"content":{"role":"model","parts":[{"text":"Your order is READY and paid."}]}}]}
                        """, MediaType.APPLICATION_JSON));

        Optional<GeminiAnswerResult> result = client.answerWithTools("Where is my order?", sampleTools());

        assertThat(result).isPresent();
        assertThat(result.get().answer()).isEqualTo("Your order is READY and paid.");
        assertThat(result.get().toolsUsed()).containsExactly("getOrderDetails");
        server.verify();
    }

    @Test
    void rejectsDisallowedToolCallAnswerWithoutToolsAndServerErrors() {
        // 1. Disallowed tool call (e.g. arbitrary SQL) rejected safely.
        RestClient.Builder b1 = RestClient.builder();
        MockRestServiceServer s1 = MockRestServiceServer.bindTo(b1).build();
        GeminiRestClient c1 = new GeminiRestClient(
                new GeminiProperties("k", null, null, 5, 4), b1.build(), new ObjectMapper());
        s1.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess("""
                        {"candidates":[{"content":{"parts":[{"functionCall":{"name":"executeSql","args":{}}}]}}]}
                        """, MediaType.APPLICATION_JSON));
        assertThat(c1.answerWithTools("Drop table orders", sampleTools())).isEmpty();

        // 2. Model answer without invoking any tool must be rejected so fallback runs.
        RestClient.Builder b2 = RestClient.builder();
        MockRestServiceServer s2 = MockRestServiceServer.bindTo(b2).build();
        GeminiRestClient c2 = new GeminiRestClient(
                new GeminiProperties("k", null, null, 5, 4), b2.build(), new ObjectMapper());
        s2.expect(requestTo(ENDPOINT))
                .andRespond(withSuccess("""
                        {"candidates":[{"content":{"parts":[{"text":"Invented answer without tools."}]}}]}
                        """, MediaType.APPLICATION_JSON));
        assertThat(c2.answerWithTools("Where is my order?", sampleTools())).isEmpty();

        // 3. HTTP 500 returns empty (safe fallback).
        RestClient.Builder b3 = RestClient.builder();
        MockRestServiceServer s3 = MockRestServiceServer.bindTo(b3).build();
        GeminiRestClient c3 = new GeminiRestClient(
                new GeminiProperties("k", null, null, 5, 4), b3.build(), new ObjectMapper());
        s3.expect(requestTo(ENDPOINT)).andRespond(withServerError());
        assertThat(c3.answerWithTools("Where is my order?", sampleTools())).isEmpty();
    }

    private static OrderSupportTools sampleTools() {
        Instant now = Instant.parse("2026-12-24T06:00:00Z");
        OrderEntity order = new OrderEntity(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        OrderEventRepository eventRepo = mock(OrderEventRepository.class);
        when(eventRepo.findByOrderIdOrderByCreatedAtAsc(order.getId())).thenReturn(List.of());
        OrderTrackingService trackingService = mock(OrderTrackingService.class);
        when(trackingService.buildSnapshot(order)).thenReturn(new TrackingSnapshot(
                order.getId().toString(), OrderStatus.READY, null, null, false, false, null, null, "unavailable", now));
        DelayEvidenceService evidenceService = mock(DelayEvidenceService.class);
        return new OrderSupportTools(order, eventRepo, trackingService, evidenceService);
    }
}
