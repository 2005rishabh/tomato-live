package com.tomato.order.controller;

import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtService;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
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
}
