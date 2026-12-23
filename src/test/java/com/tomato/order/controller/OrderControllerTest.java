package com.tomato.order.controller;

import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtService;
import com.tomato.common.exception.ApiException;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.service.OrderService;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private OrderService orderService;

    @Test
    void createsOrderForAuthenticatedCustomer() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.CUSTOMER);
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        when(orderService.createOrder(
                eq(new JwtPrincipal(userId, Role.CUSTOMER)),
                eq("idem-key-1"),
                any(CreateOrderRequest.class)
        )).thenReturn(new OrderResponse(
                "ORD-101",
                OrderStatus.PLACED,
                new BigDecimal("350.00"),
                "CUST-1",
                restaurantId.toString(),
                null,
                PaymentStatus.PENDING,
                new BigDecimal("300.00"),
                new BigDecimal("50.00"),
                now,
                now
        ));

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", "idem-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": [
                                    { "item_id": "MARGHERITA", "quantity": 1 }
                                  ]
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value("ORD-101"))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(350.00));

        verify(orderService).createOrder(
                eq(new JwtPrincipal(userId, Role.CUSTOMER)),
                eq("idem-key-1"),
                any(CreateOrderRequest.class)
        );
    }

    @Test
    void returns409ErrorResponseWhenIdempotencyKeyConflictsWithDifferentPayload() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.CUSTOMER);

        when(orderService.createOrder(
                eq(new JwtPrincipal(userId, Role.CUSTOMER)),
                eq("idem-conflict"),
                any(CreateOrderRequest.class)
        )).thenThrow(new ApiException(
                HttpStatus.CONFLICT,
                "Idempotency-Key was already used with a different request payload"
        ));

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", "idem-conflict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": [
                                    { "item_id": "MARGHERITA", "quantity": 2 }
                                  ]
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value(
                        "Idempotency-Key was already used with a different request payload"))
                .andExpect(jsonPath("$.path").value("/api/orders"));
    }

    @Test
    void rejectsMissingIdempotencyKeyAndInvalidBody() throws Exception {
        String token = jwtService.generateToken(UUID.randomUUID(), Role.CUSTOMER);
        UUID restaurantId = UUID.randomUUID();

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": [{ "item_id": "MARGHERITA", "quantity": 1 }]
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", "idem-key-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "items": []
                                }
                                """.formatted(restaurantId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void rejectsUnauthenticatedAndNonCustomerCallers() throws Exception {
        String validBody = """
                {
                  "restaurant_id": "%s",
                  "items": [{ "item_id": "MARGHERITA", "quantity": 1 }]
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(post("/api/orders")
                        .header("Idempotency-Key", "idem-key-3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isUnauthorized());

        for (Role role : new Role[]{Role.RIDER, Role.RESTAURANT, Role.ADMIN}) {
            String token = jwtService.generateToken(UUID.randomUUID(), role);
            mockMvc.perform(post("/api/orders")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header("Idempotency-Key", "idem-key-3")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(validBody))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void getsOrderAndMapsUnauthorizedForbiddenAndNotFoundResponses() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");
        String token = jwtService.generateToken(userId, Role.CUSTOMER);

        when(orderService.getOrder(new JwtPrincipal(userId, Role.CUSTOMER), orderId))
                .thenReturn(new OrderResponse(
                        orderId.toString(),
                        OrderStatus.READY,
                        new BigDecimal("350.00"),
                        "CUST-1",
                        "REST-1",
                        null,
                        PaymentStatus.PAID,
                        new BigDecimal("300.00"),
                        new BigDecimal("50.00"),
                        now,
                        now
                ));

        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.total").value(350.00));

        mockMvc.perform(get("/api/orders/" + orderId))
                .andExpect(status().isUnauthorized());

        UUID otherUserId = UUID.randomUUID();
        String otherToken = jwtService.generateToken(otherUserId, Role.CUSTOMER);
        when(orderService.getOrder(new JwtPrincipal(otherUserId, Role.CUSTOMER), orderId))
                .thenThrow(new AccessDeniedException("Caller is not authorized to access this order"));
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        UUID missingId = UUID.randomUUID();
        when(orderService.getOrder(new JwtPrincipal(userId, Role.CUSTOMER), missingId))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "Order not found"));
        mockMvc.perform(get("/api/orders/" + missingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void updatesOrderStatusAndMaps401And409Responses() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");
        String restaurantToken = jwtService.generateToken(userId, Role.RESTAURANT);

        when(orderService.updateOrderStatus(
                new JwtPrincipal(userId, Role.RESTAURANT), orderId, OrderStatus.ACCEPTED))
                .thenReturn(new OrderResponse(
                        orderId.toString(),
                        OrderStatus.ACCEPTED,
                        new BigDecimal("350.00"),
                        "CUST-1",
                        "REST-1",
                        null,
                        PaymentStatus.PAID,
                        new BigDecimal("300.00"),
                        new BigDecimal("50.00"),
                        now,
                        now
                ));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.total").value(350.00));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isUnauthorized());

        when(orderService.updateOrderStatus(
                new JwtPrincipal(userId, Role.RESTAURANT), orderId, OrderStatus.DELIVERED))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "Illegal order status transition: ACCEPTED -> DELIVERED"));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + restaurantToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DELIVERED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("Illegal order status transition: ACCEPTED -> DELIVERED"))
                .andExpect(jsonPath("$.path").value("/api/orders/" + orderId + "/status"));
    }
}
