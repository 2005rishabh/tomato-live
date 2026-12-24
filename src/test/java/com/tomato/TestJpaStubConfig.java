package com.tomato;

import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.repository.UserRepository;
import com.tomato.dispatch.offer.DispatchAttemptRepository;
import com.tomato.dispatch.offer.RiderOfferRepository;
import com.tomato.dispatch.outbox.OutboxEventRepository;
import com.tomato.order.repository.IdempotencyKeyRepository;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.WebhookEventRepository;
import com.tomato.support.classifier.OrderDelayAssessmentRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import static org.mockito.Mockito.mock;

/**
 * Provides mock JPA repository beans solely while the {@code test} profile excludes
 * JDBC/JPA/Flyway auto-configuration (until Testcontainers datasource wiring is active).
 * Automatically backs off whenever a real repository bean or {@code @MockitoBean} is present.
 */
@Configuration
@Profile("test")
public class TestJpaStubConfig {

    @Bean
    @ConditionalOnMissingBean(UserRepository.class)
    UserRepository userRepositoryStub() {
        return mock(UserRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(CustomerRepository.class)
    CustomerRepository customerRepositoryStub() {
        return mock(CustomerRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(RestaurantRepository.class)
    RestaurantRepository restaurantRepositoryStub() {
        return mock(RestaurantRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(RiderRepository.class)
    RiderRepository riderRepositoryStub() {
        return mock(RiderRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(OrderRepository.class)
    OrderRepository orderRepositoryStub() {
        return mock(OrderRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(OrderEventRepository.class)
    OrderEventRepository orderEventRepositoryStub() {
        return mock(OrderEventRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(IdempotencyKeyRepository.class)
    IdempotencyKeyRepository idempotencyKeyRepositoryStub() {
        return mock(IdempotencyKeyRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(PaymentRepository.class)
    PaymentRepository paymentRepositoryStub() {
        return mock(PaymentRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(WebhookEventRepository.class)
    WebhookEventRepository webhookEventRepositoryStub() {
        return mock(WebhookEventRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(OutboxEventRepository.class)
    OutboxEventRepository outboxEventRepositoryStub() {
        return mock(OutboxEventRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(RiderOfferRepository.class)
    RiderOfferRepository riderOfferRepositoryStub() {
        return mock(RiderOfferRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(DispatchAttemptRepository.class)
    DispatchAttemptRepository dispatchAttemptRepositoryStub() {
        return mock(DispatchAttemptRepository.class);
    }

    @Bean
    @ConditionalOnMissingBean(OrderDelayAssessmentRepository.class)
    OrderDelayAssessmentRepository orderDelayAssessmentRepositoryStub() {
        return mock(OrderDelayAssessmentRepository.class);
    }
}
