package com.tomato.actor.service;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.entity.UserEntity;
import com.tomato.auth.repository.UserRepository;
import com.tomato.auth.service.UserLookupService;
import com.tomato.common.exception.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ActorService {

    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final UserLookupService userLookupService;

    public ActorService(
            UserRepository userRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            UserLookupService userLookupService
    ) {
        this.userRepository = userRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.userLookupService = userLookupService;
    }

    @Transactional
    public CustomerEntity createCustomer(String email, String rawPassword, String name) {
        String validName = requireNonBlank(name, "name");
        Instant now = Instant.now();
        UserEntity user = createUser(email, rawPassword, Role.CUSTOMER, now);
        CustomerEntity customer = new CustomerEntity(UUID.randomUUID(), user.getId(), validName, now);
        return customerRepository.save(customer);
    }

    @Transactional
    public RestaurantEntity createRestaurant(
            String email,
            String rawPassword,
            String name,
            double latitude,
            double longitude
    ) {
        String validName = requireNonBlank(name, "name");
        validateCoordinates(latitude, longitude);
        Instant now = Instant.now();
        UserEntity user = createUser(email, rawPassword, Role.RESTAURANT, now);
        RestaurantEntity restaurant = new RestaurantEntity(
                UUID.randomUUID(), user.getId(), validName, latitude, longitude, now);
        return restaurantRepository.save(restaurant);
    }

    @Transactional
    public RiderEntity createRider(String email, String rawPassword, int capacity) {
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0");
        }
        Instant now = Instant.now();
        UserEntity user = createUser(email, rawPassword, Role.RIDER, now);
        RiderEntity rider = new RiderEntity(UUID.randomUUID(), user.getId(), capacity, 0, now);
        return riderRepository.save(rider);
    }

    @Transactional
    public UserEntity createAdmin(String email, String rawPassword) {
        return createUser(email, rawPassword, Role.ADMIN, Instant.now());
    }

    private UserEntity createUser(String email, String rawPassword, Role role, Instant now) {
        String normalizedEmail = UserLookupService.normalizeEmail(requireNonBlank(email, "email"));
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ApiException(HttpStatus.CONFLICT, "Email is already registered");
        }
        String passwordHash = userLookupService.hashPassword(rawPassword);
        UserEntity user = new UserEntity(UUID.randomUUID(), normalizedEmail, passwordHash, role, now);
        return userRepository.save(user);
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private static void validateCoordinates(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
            throw new IllegalArgumentException("latitude must be between -90 and 90");
        }
        if (!Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
            throw new IllegalArgumentException("longitude must be between -180 and 180");
        }
    }
}
