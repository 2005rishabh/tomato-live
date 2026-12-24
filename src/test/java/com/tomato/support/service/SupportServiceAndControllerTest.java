package com.tomato.support.service;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtService;
import com.tomato.auth.service.AuthorizationService;
import com.tomato.common.exception.ApiException;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.support.classifier.DelayClassificationResult;
import com.tomato.support.classifier.DelayClassificationService;
import com.tomato.support.classifier.DelayEvidence;
import com.tomato.support.classifier.DelayEvidenceService;
import com.tomato.support.classifier.DelayReason;
import com.tomato.support.dto.SupportAskRequest;
import com.tomato.support.dto.SupportAskResponse;
import com.tomato.support.gemini.GeminiAnswerResult;
import com.tomato.support.gemini.GeminiSupportClient;
import com.tomato.tracking.service.OrderTrackingService;
import com.tomato.tracking.sse.TrackingSnapshot;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SupportServiceAndControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-24T06:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private SupportService mockedSupportService;

    private OrderRepository orderRepository;
    private CustomerRepository customerRepository;
    private OrderTrackingService trackingService;
    private DelayEvidenceService evidenceService;
    private DelayClassificationService classificationService;
    private GeminiSupportClient geminiClient;
    private SupportService service;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        customerRepository = mock(CustomerRepository.class);
        trackingService = mock(OrderTrackingService.class);
        evidenceService = mock(DelayEvidenceService.class);
        classificationService = mock(DelayClassificationService.class);
        geminiClient = mock(GeminiSupportClient.class);
        service = new SupportService(
                orderRepository, mock(OrderEventRepository.class), customerRepository,
                new AuthorizationService(), trackingService, evidenceService,
                classificationService, geminiClient
        );
    }

    @Test
    void rejectsUnknownOrderAndAnotherCustomersOrder() {
        UUID missingId = UUID.randomUUID();
        when(orderRepository.findById(missingId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.ask(
                new JwtPrincipal(UUID.randomUUID(), Role.CUSTOMER),
                new SupportAskRequest(missingId, "Where is my order?")))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);

        UUID orderId = UUID.randomUUID();
        UUID ownerCustomerId = UUID.randomUUID();
        UUID ownerUserId = UUID.randomUUID();
        OrderEntity order = new OrderEntity(
                orderId, ownerCustomerId, UUID.randomUUID(), OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), NOW);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(ownerCustomerId))
                .thenReturn(Optional.of(new CustomerEntity(ownerCustomerId, ownerUserId, "Alice", NOW)));

        assertThatThrownBy(() -> service.ask(
                new JwtPrincipal(UUID.randomUUID(), Role.CUSTOMER),
                new SupportAskRequest(orderId, "Where is my order?")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void returnsSafeFactualFallbackWhenGeminiUnavailableStaleLocationOrMissingRider() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        OrderEntity order = new OrderEntity(
                orderId, customerId, UUID.randomUUID(), OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), NOW);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", NOW)));
        when(trackingService.buildSnapshot(order)).thenReturn(new TrackingSnapshot(
                orderId.toString(), OrderStatus.READY, null, null, false, true, 120L, null, "unavailable", NOW));

        DelayEvidence evidence = new DelayEvidence(
                orderId.toString(), OrderStatus.READY, PaymentStatus.PAID, false,
                18L, 10L, 6L, 5L, null, 20L, 1, 0, List.of("evt-1"), true, DelayReason.RESTAURANT_PREP_DELAY);
        when(evidenceService.collectEvidence(order)).thenReturn(evidence);
        when(classificationService.classifyFromEvidence(evidence)).thenReturn(new DelayClassificationResult(
                DelayReason.RESTAURANT_PREP_DELAY,
                "Restaurant preparation took 18 minutes against a 10-minute target.",
                List.of("evt-1"), false));
        when(geminiClient.isConfigured()).thenReturn(false);

        SupportAskResponse fallback = service.ask(
                new JwtPrincipal(customerUserId, Role.CUSTOMER),
                new SupportAskRequest(orderId, "Why is my order late?"));

        assertThat(fallback.fallback()).isTrue();
        assertThat(fallback.answer()).contains("READY").contains("18 minutes").contains("No rider is assigned yet");
        assertThat(fallback.verifiedFacts().status()).isEqualTo(OrderStatus.READY);
        assertThat(fallback.verifiedFacts().delayReason()).isEqualTo(DelayReason.RESTAURANT_PREP_DELAY);
        assertThat(fallback.verifiedFacts().locationStale()).isTrue();
        assertThat(fallback.verifiedFacts().etaMinutes()).isNull();

        // When Gemini succeeds, verified_facts still come strictly from the backend.
        when(geminiClient.isConfigured()).thenReturn(true);
        when(geminiClient.answerWithTools(eq("Where is my order?"), any()))
                .thenReturn(Optional.of(new GeminiAnswerResult("Your order is ready.", List.of("getOrderDetails"))));

        SupportAskResponse aiResp = service.ask(
                new JwtPrincipal(customerUserId, Role.CUSTOMER),
                new SupportAskRequest(orderId, "Where is my order?"));
        assertThat(aiResp.fallback()).isFalse();
        assertThat(aiResp.toolsUsed()).containsExactly("getOrderDetails");
        assertThat(aiResp.verifiedFacts().status()).isEqualTo(OrderStatus.READY);
    }

    @Test
    void supportEndpointEnforcesCustomerRoleAndReturnsVerifiedFacts() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String customerToken = jwtService.generateToken(userId, Role.CUSTOMER);
        String riderToken = jwtService.generateToken(UUID.randomUUID(), Role.RIDER);

        when(mockedSupportService.ask(
                eq(new JwtPrincipal(userId, Role.CUSTOMER)),
                eq(new SupportAskRequest(orderId, "Where is my order?"))))
                .thenReturn(new SupportAskResponse(
                        "Your order is READY.",
                        new SupportAskResponse.VerifiedFacts(
                                OrderStatus.READY, PaymentStatus.PAID, DelayReason.ON_TIME, 8, true, false, 4L),
                        List.of("getOrderDetails", "getRiderLocation"),
                        false));

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"" + orderId + "\",\"question\":\"Where is my order?\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/support/ask")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"" + orderId + "\",\"question\":\"Where is my order?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Your order is READY."))
                .andExpect(jsonPath("$.verified_facts.status").value("READY"))
                .andExpect(jsonPath("$.verified_facts.eta_minutes").value(8))
                .andExpect(jsonPath("$.tools_used[0]").value("getOrderDetails"));
    }
}
