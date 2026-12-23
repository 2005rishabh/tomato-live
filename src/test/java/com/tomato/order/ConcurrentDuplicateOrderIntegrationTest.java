package com.tomato.order;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.service.ActorService;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.common.exception.ApiException;
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.repository.IdempotencyKeyRepository;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.OrderService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
        "spring.ai.model.chat=none",
        "app.eval.enabled=false",
        "app.jwt.secret=concurrent-test-jwt-secret-at-least-32-bytes-long",
        "app.payment.webhook-secret=concurrent-test-webhook-secret"
})
class ConcurrentDuplicateOrderIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private ActorService actorService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderEventRepository orderEventRepository;

    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @Test
    void concurrentDuplicateRequestsCreateExactlyOneOrderAndRejectPayloadMismatch() throws Exception {
        String suffix = UUID.randomUUID().toString();
        CustomerEntity customer = actorService.createCustomer(
                "cust-" + suffix + "@example.com", "pw-1234", "Alice");
        RestaurantEntity restaurant = actorService.createRestaurant(
                "rest-" + suffix + "@example.com", "pw-1234", "Tomato Bistro", 28.4595, 77.0266);

        JwtPrincipal principal = new JwtPrincipal(customer.getUserId(), Role.CUSTOMER);
        String idempotencyKey = "idem-concurrent-" + suffix;
        CreateOrderRequest request = new CreateOrderRequest(
                restaurant.getId(),
                List.of(new CreateOrderItemRequest("MARGHERITA", 1))
        );

        int threads = 10;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<OrderResponse>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    return orderService.createOrder(principal, idempotencyKey, request);
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<OrderResponse> responses = new ArrayList<>();
            for (Future<OrderResponse> future : futures) {
                responses.add(future.get(15, TimeUnit.SECONDS));
            }

            Set<String> orderIds = responses.stream().map(OrderResponse::id).collect(Collectors.toSet());
            assertThat(orderIds).hasSize(1);
            UUID onlyOrderId = UUID.fromString(orderIds.iterator().next());

            assertThat(responses).allSatisfy(resp -> {
                assertThat(resp.total()).isEqualByComparingTo("350.00");
                assertThat(resp.status().name()).isEqualTo("PLACED");
            });

            long orderCount = orderRepository.findAll().stream()
                    .filter(o -> o.getCustomerId().equals(customer.getId()))
                    .count();
            assertThat(orderCount).isEqualTo(1);
            assertThat(orderEventRepository.findByOrderIdOrderByCreatedAtAsc(onlyOrderId)).hasSize(1);
            assertThat(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customer.getId(), idempotencyKey))
                    .isPresent();
        }

        // Same key with different payload must fail with 409 Conflict without creating another order.
        CreateOrderRequest mismatched = new CreateOrderRequest(
                restaurant.getId(),
                List.of(new CreateOrderItemRequest("MARGHERITA", 2))
        );
        assertThatThrownBy(() -> orderService.createOrder(principal, idempotencyKey, mismatched))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);

        long finalOrderCount = orderRepository.findAll().stream()
                .filter(o -> o.getCustomerId().equals(customer.getId()))
                .count();
        assertThat(finalOrderCount).isEqualTo(1);
    }
}
