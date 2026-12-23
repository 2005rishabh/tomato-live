package com.tomato.dispatch;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.entity.UserEntity;
import com.tomato.auth.repository.UserRepository;
import com.tomato.common.exception.ApiException;
import com.tomato.dispatch.offer.RiderOfferEntity;
import com.tomato.dispatch.offer.RiderOfferRepository;
import com.tomato.dispatch.offer.RiderOfferStatus;
import com.tomato.dispatch.service.OfferPersistenceService;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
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

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
        "spring.ai.model.chat=none",
        "app.eval.enabled=false",
        "app.dispatch.worker.enabled=false",
        "app.jwt.secret=dispatch-it-jwt-secret-at-least-32-bytes-long",
        "app.payment.webhook-secret=dispatch-it-webhook-secret"
})
class DispatchConcurrencyPostgresIntegrationTest {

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
    private RiderRepository riderRepository;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private RiderOfferRepository offerRepository;
    @Autowired
    private OfferPersistenceService offerPersistenceService;

    @Test
    void twoRidersAcceptingSameOrderAllowsExactlyOneWinner() throws Exception {
        Instant now = Instant.now();
        CustomerEntity customer = createCustomer(now);
        RestaurantEntity restaurant = createRestaurant(now);
        RiderEntity rider1 = createRider(2, now);
        RiderEntity rider2 = createRider(2, now);
        OrderEntity order = createReadyOrder(customer.getId(), restaurant.getId(), now);

        RiderOfferEntity offer1 = offerRepository.save(new RiderOfferEntity(
                UUID.randomUUID(), order.getId(), rider1.getId(), RiderOfferStatus.PENDING, now.plusSeconds(30), 1, now));
        RiderOfferEntity offer2 = offerRepository.save(new RiderOfferEntity(
                UUID.randomUUID(), order.getId(), rider2.getId(), RiderOfferStatus.PENDING, now.plusSeconds(30), 1, now));

        AtomicInteger wins = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        runConcurrently(List.of(
                () -> tryAccept(order.getId(), rider1.getId(), offer1.getId(), now, wins, conflicts),
                () -> tryAccept(order.getId(), rider2.getId(), offer2.getId(), now, wins, conflicts)
        ));

        assertThat(wins.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(1);

        OrderEntity reloadedOrder = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(reloadedOrder.getRiderId()).isIn(rider1.getId(), rider2.getId());
    }

    @Test
    void oneRiderAtCapacityOneAcceptingTwoOrdersAllowsExactlyOneWinner() throws Exception {
        Instant now = Instant.now();
        CustomerEntity customer = createCustomer(now);
        RestaurantEntity restaurant = createRestaurant(now);
        RiderEntity rider = createRider(1, now);
        OrderEntity order1 = createReadyOrder(customer.getId(), restaurant.getId(), now);
        OrderEntity order2 = createReadyOrder(customer.getId(), restaurant.getId(), now);

        RiderOfferEntity offer1 = offerRepository.save(new RiderOfferEntity(
                UUID.randomUUID(), order1.getId(), rider.getId(), RiderOfferStatus.PENDING, now.plusSeconds(30), 1, now));
        RiderOfferEntity offer2 = offerRepository.save(new RiderOfferEntity(
                UUID.randomUUID(), order2.getId(), rider.getId(), RiderOfferStatus.PENDING, now.plusSeconds(30), 1, now));

        AtomicInteger wins = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        runConcurrently(List.of(
                () -> tryAccept(order1.getId(), rider.getId(), offer1.getId(), now, wins, conflicts),
                () -> tryAccept(order2.getId(), rider.getId(), offer2.getId(), now, wins, conflicts)
        ));

        assertThat(wins.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(1);

        RiderEntity reloadedRider = riderRepository.findById(rider.getId()).orElseThrow();
        assertThat(reloadedRider.getActiveOrders()).isEqualTo(1);
        assertThat(reloadedRider.getActiveOrders()).isLessThanOrEqualTo(reloadedRider.getCapacity());
    }

    private void tryAccept(
            UUID orderId, UUID riderId, UUID offerId, Instant now,
            AtomicInteger wins, AtomicInteger conflicts
    ) {
        try {
            offerPersistenceService.acceptOfferAtomically(orderId, riderId, offerId, now);
            wins.incrementAndGet();
        } catch (ApiException ex) {
            if (ex.getStatus() == HttpStatus.CONFLICT) {
                conflicts.incrementAndGet();
            } else {
                throw ex;
            }
        }
    }

    private static void runConcurrently(List<Runnable> tasks) throws Exception {
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<? extends Future<?>> futures = tasks.stream().map(task -> pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
                task.run();
            })).toList();
            ready.await();
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private CustomerEntity createCustomer(Instant now) {
        UserEntity user = userRepository.save(
                new UserEntity(UUID.randomUUID(), "c-" + UUID.randomUUID() + "@t.local", "h", Role.CUSTOMER, now));
        return customerRepository.save(new CustomerEntity(UUID.randomUUID(), user.getId(), "C", now));
    }

    private RestaurantEntity createRestaurant(Instant now) {
        UserEntity user = userRepository.save(
                new UserEntity(UUID.randomUUID(), "r-" + UUID.randomUUID() + "@t.local", "h", Role.RESTAURANT, now));
        return restaurantRepository.save(new RestaurantEntity(UUID.randomUUID(), user.getId(), "R", 28.45, 77.02, now));
    }

    private RiderEntity createRider(int capacity, Instant now) {
        UserEntity user = userRepository.save(
                new UserEntity(UUID.randomUUID(), "d-" + UUID.randomUUID() + "@t.local", "h", Role.RIDER, now));
        return riderRepository.save(new RiderEntity(UUID.randomUUID(), user.getId(), capacity, 0, now));
    }

    private OrderEntity createReadyOrder(UUID customerId, UUID restaurantId, Instant now) {
        return orderRepository.save(new OrderEntity(
                UUID.randomUUID(), customerId, restaurantId, OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now));
    }
}
