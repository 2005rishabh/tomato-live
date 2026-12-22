package com.tomato.actor.service;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.config.PasswordConfig;
import com.tomato.auth.entity.Role;
import com.tomato.auth.entity.UserEntity;
import com.tomato.auth.repository.UserRepository;
import com.tomato.auth.service.UserLookupService;
import com.tomato.common.exception.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ActorServiceTest {

    private UserRepository userRepository;
    private CustomerRepository customerRepository;
    private RestaurantRepository restaurantRepository;
    private RiderRepository riderRepository;
    private UserLookupService userLookupService;
    private ActorService actorService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        customerRepository = mock(CustomerRepository.class);
        restaurantRepository = mock(RestaurantRepository.class);
        riderRepository = mock(RiderRepository.class);
        userLookupService = new UserLookupService(userRepository, new PasswordConfig().passwordEncoder());
        actorService = new ActorService(
                userRepository,
                customerRepository,
                restaurantRepository,
                riderRepository,
                userLookupService
        );

        when(userRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(customerRepository.save(any(CustomerEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(restaurantRepository.save(any(RestaurantEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(riderRepository.save(any(RiderEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createsCustomerWithHashedPasswordAndNormalizedEmail() {
        CustomerEntity customer = actorService.createCustomer("  Alice@Example.com ", "raw-pass", "  Alice ");

        ArgumentCaptor<UserEntity> userCaptor = ArgumentCaptor.forClass(UserEntity.class);
        verify(userRepository).save(userCaptor.capture());
        UserEntity savedUser = userCaptor.getValue();

        assertThat(savedUser.getEmail()).isEqualTo("alice@example.com");
        assertThat(savedUser.getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(savedUser.getPasswordHash()).isNotEqualTo("raw-pass");
        assertThat(userLookupService.verifyPassword("raw-pass", savedUser.getPasswordHash())).isTrue();
        assertThat(customer.getUserId()).isEqualTo(savedUser.getId());
        assertThat(customer.getName()).isEqualTo("Alice");
    }

    @Test
    void createsRestaurantWithValidatedCoordinates() {
        RestaurantEntity restaurant = actorService.createRestaurant(
                "rest@example.com", "pw", "Tomato Bistro", 28.4595, 77.0266);

        assertThat(restaurant.getName()).isEqualTo("Tomato Bistro");
        assertThat(restaurant.getLatitude()).isEqualTo(28.4595);
        assertThat(restaurant.getLongitude()).isEqualTo(77.0266);
        verify(restaurantRepository).save(restaurant);
    }

    @Test
    void createsRiderWithZeroActiveOrdersAndCapacity() {
        RiderEntity rider = actorService.createRider("rider@example.com", "pw", 2);

        assertThat(rider.getCapacity()).isEqualTo(2);
        assertThat(rider.getActiveOrders()).isZero();
        verify(riderRepository).save(rider);
    }

    @Test
    void createsAdminUserWithoutActorProfileRow() {
        UserEntity admin = actorService.createAdmin("admin@example.com", "admin-pw");

        assertThat(admin.getRole()).isEqualTo(Role.ADMIN);
        assertThat(admin.getEmail()).isEqualTo("admin@example.com");
        assertThat(userLookupService.verifyPassword("admin-pw", admin.getPasswordHash())).isTrue();
        verify(customerRepository, never()).save(any());
        verify(restaurantRepository, never()).save(any());
        verify(riderRepository, never()).save(any());
    }

    @Test
    void rejectsDuplicateEmailWith409Conflict() {
        when(userRepository.existsByEmailIgnoreCase("dup@example.com")).thenReturn(true);

        assertThatThrownBy(() -> actorService.createCustomer("DUP@example.com", "pw", "Alice"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void rejectsInvalidCoordinatesAndNegativeCapacity() {
        assertThatThrownBy(() -> actorService.createRestaurant("r@example.com", "pw", "Bad", 91.0, 77.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> actorService.createRestaurant("r@example.com", "pw", "Bad", 28.0, 181.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> actorService.createRider("rider@example.com", "pw", -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
