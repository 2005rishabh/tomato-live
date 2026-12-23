package com.tomato.payment;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.entity.UserEntity;
import com.tomato.auth.repository.UserRepository;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.payment.dto.PaymentWebhookResponse;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.WebhookEventRepository;
import com.tomato.payment.service.PaymentWebhookService;
import com.tomato.payment.signature.WebhookHmacCalculator;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
        "spring.ai.model.chat=none",
        "app.eval.enabled=false",
        "app.jwt.secret=webhook-it-jwt-secret-at-least-32-bytes-long",
        "app.payment.webhook-secret=whsec_aiopen_r2_test"
})
class WebhookEventRepositoryPostgresIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private RestaurantRepository restaurantRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private WebhookEventRepository webhookEventRepository;

    @Autowired
    private PaymentWebhookService webhookService;

    @Autowired
    private WebhookHmacCalculator hmacCalculator;

    @Test
    void concurrentDuplicateWebhooksMarkOrderPaidAndInsertPaymentExactlyOnce() throws Exception {
        Instant now = Instant.now();
        UserEntity customerUser = userRepository.save(
                new UserEntity(UUID.randomUUID(), "cust-wh-" + UUID.randomUUID() + "@test.local", "hash", Role.CUSTOMER, now));
        UserEntity restaurantUser = userRepository.save(
                new UserEntity(UUID.randomUUID(), "rest-wh-" + UUID.randomUUID() + "@test.local", "hash", Role.RESTAURANT, now));
        CustomerEntity customer = customerRepository.save(
                new CustomerEntity(UUID.randomUUID(), customerUser.getId(), "Cust", now));
        RestaurantEntity restaurant = restaurantRepository.save(
                new RestaurantEntity(UUID.randomUUID(), restaurantUser.getId(), "Rest", 28.45, 77.02, now));
        OrderEntity order = orderRepository.save(new OrderEntity(
                UUID.randomUUID(),
                customer.getId(),
                restaurant.getId(),
                OrderStatus.PLACED,
                PaymentStatus.PENDING,
                new BigDecimal("300.00"),
                new BigDecimal("50.00"),
                new BigDecimal("350.00"),
                now
        ));

        String eventId = "evt_concurrent_" + UUID.randomUUID();
        byte[] rawBody = """
                {"id":"%s","type":"payment.succeeded","data":{"order_id":"%s","amount":350.00}}
                """.formatted(eventId, order.getId()).getBytes(StandardCharsets.UTF_8);
        String sig = "t=" + now.getEpochSecond() + ",v1=" + hmacCalculator.computeHmacHex(now.getEpochSecond(), rawBody);

        int threads = 5;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<PaymentWebhookResponse>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return webhookService.handleWebhook(rawBody, sig);
                }));
            }
            ready.await();
            start.countDown();

            long processedCount = 0;
            long duplicateCount = 0;
            for (Future<PaymentWebhookResponse> f : futures) {
                String status = f.get().status();
                if ("processed".equals(status)) {
                    processedCount++;
                } else if ("duplicate".equals(status)) {
                    duplicateCount++;
                }
            }
            assertThat(processedCount).isEqualTo(1);
            assertThat(duplicateCount).isEqualTo(threads - 1);
        } finally {
            pool.shutdownNow();
        }

        OrderEntity reloaded = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(reloaded.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(webhookEventRepository.findByProviderEventId(eventId)).isPresent();
        assertThat(paymentRepository.findByProviderReference(eventId)).isPresent();
        assertThat(paymentRepository.findAll().stream()
                .filter(p -> p.getOrderId().equals(order.getId()))
                .count()).isEqualTo(1);
    }
}
