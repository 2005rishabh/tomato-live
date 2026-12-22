package com.tomato.actor.service;

import com.tomato.actor.dto.EvalActorsRequest;
import com.tomato.actor.dto.EvalActorsResponse;
import com.tomato.actor.dto.EvalNearRequest;
import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtProperties;
import com.tomato.auth.jwt.JwtService;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.doubleThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EvalActorsServiceTest {

    private ActorService actorService;
    private JwtService jwtService;
    private RiderLocationRedisStore riderLocationRedisStore;
    private EvalActorsService evalActorsService;
    private Set<String> seenEmails;
    private Map<String, UUID> actorUserIds;
    private List<RestaurantEntity> createdRestaurants;

    @BeforeEach
    void setUp() {
        actorService = mock(ActorService.class);
        jwtService = new JwtService(
                new JwtProperties("eval-actors-service-test-secret-at-least-32-bytes", 60));
        riderLocationRedisStore = mock(RiderLocationRedisStore.class);
        evalActorsService = new EvalActorsService(actorService, jwtService, riderLocationRedisStore);
        seenEmails = new HashSet<>();
        actorUserIds = new HashMap<>();
        createdRestaurants = new ArrayList<>();

        when(actorService.createRider(anyString(), anyString(), anyInt()))
                .thenAnswer(inv -> {
                    seenEmails.add(inv.getArgument(0));
                    RiderEntity entity = new RiderEntity(
                            UUID.randomUUID(), UUID.randomUUID(), inv.getArgument(2), 0, Instant.now());
                    actorUserIds.put(entity.getId().toString(), entity.getUserId());
                    return entity;
                });
        when(actorService.createRestaurant(anyString(), anyString(), anyString(), anyDouble(), anyDouble()))
                .thenAnswer(inv -> {
                    seenEmails.add(inv.getArgument(0));
                    RestaurantEntity entity = new RestaurantEntity(
                            UUID.randomUUID(), UUID.randomUUID(), inv.getArgument(2),
                            inv.getArgument(3), inv.getArgument(4), Instant.now());
                    actorUserIds.put(entity.getId().toString(), entity.getUserId());
                    createdRestaurants.add(entity);
                    return entity;
                });
        when(actorService.createCustomer(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    seenEmails.add(inv.getArgument(0));
                    CustomerEntity entity = new CustomerEntity(
                            UUID.randomUUID(), UUID.randomUUID(), inv.getArgument(2), Instant.now());
                    actorUserIds.put(entity.getId().toString(), entity.getUserId());
                    return entity;
                });
    }

    @Test
    void createsRequestedCountsAcrossAllActorTypesWithUniqueEmails() {
        EvalActorsRequest request = new EvalActorsRequest(
                3, 2, 4, new EvalNearRequest(28.4595, 77.0266), 2);

        EvalActorsResponse response = evalActorsService.createActors(request);

        assertThat(response.riders()).hasSize(3);
        assertThat(response.restaurants()).hasSize(2);
        assertThat(response.customers()).hasSize(4);
        assertThat(seenEmails).hasSize(9);

        verify(actorService, times(3)).createRider(anyString(), anyString(), eq(2));
        verify(actorService, times(2)).createRestaurant(
                anyString(), anyString(), anyString(), anyDouble(), anyDouble());
        verify(actorService, times(4)).createCustomer(anyString(), anyString(), anyString());

        // Every created rider must be seeded into Redis near the requested coordinate.
        response.riders().forEach(rider -> verify(riderLocationRedisStore).recordLocation(
                eq(rider.id()),
                doubleThat(lat -> Math.abs(lat - 28.4595) <= 0.01),
                doubleThat(lng -> Math.abs(lng - 77.0266) <= 0.01),
                any(Instant.class)
        ));

        // Second batch must not collide on emails.
        evalActorsService.createActors(request);
        assertThat(seenEmails).hasSize(18);
    }

    @Test
    void createsNoActorsWhenAllCountsAreZero() {
        EvalActorsRequest request = new EvalActorsRequest(
                0, 0, 0, new EvalNearRequest(28.4595, 77.0266), 2);

        EvalActorsResponse response = evalActorsService.createActors(request);

        assertThat(response.riders()).isEmpty();
        assertThat(response.restaurants()).isEmpty();
        assertThat(response.customers()).isEmpty();
        verifyNoInteractions(actorService);
        verifyNoInteractions(riderLocationRedisStore);
    }

    @Test
    void returnedRiderCapacityMatchesRequestAndIdsAreNonBlank() {
        EvalActorsRequest request = new EvalActorsRequest(
                2, 1, 1, new EvalNearRequest(28.4595, 77.0266), 5);

        EvalActorsResponse response = evalActorsService.createActors(request);

        assertThat(response.riders()).allSatisfy(rider -> {
            assertThat(rider.id()).isNotBlank();
            assertThat(rider.capacity()).isEqualTo(5);
            assertThat(jwtService.parseAndValidate(rider.token()).role()).isEqualTo(Role.RIDER);
        });
    }

    @Test
    void generatesValidSignedJwtMatchingEachActorsUserIdAndRole() {
        EvalActorsRequest request = new EvalActorsRequest(
                2, 2, 2, new EvalNearRequest(28.4595, 77.0266), 2);

        EvalActorsResponse response = evalActorsService.createActors(request);
        Set<String> tokens = new HashSet<>();

        assertThat(response.riders()).allSatisfy(rider -> {
            assertThat(tokens.add(rider.token())).isTrue();
            JwtPrincipal principal = jwtService.parseAndValidate(rider.token());
            assertThat(principal.userId()).isEqualTo(actorUserIds.get(rider.id()));
            assertThat(principal.role()).isEqualTo(Role.RIDER);
        });

        assertThat(response.restaurants()).allSatisfy(restaurant -> {
            assertThat(tokens.add(restaurant.token())).isTrue();
            JwtPrincipal principal = jwtService.parseAndValidate(restaurant.token());
            assertThat(principal.userId()).isEqualTo(actorUserIds.get(restaurant.id()));
            assertThat(principal.role()).isEqualTo(Role.RESTAURANT);
        });

        assertThat(response.customers()).allSatisfy(customer -> {
            assertThat(tokens.add(customer.token())).isTrue();
            JwtPrincipal principal = jwtService.parseAndValidate(customer.token());
            assertThat(principal.userId()).isEqualTo(actorUserIds.get(customer.id()));
            assertThat(principal.role()).isEqualTo(Role.CUSTOMER);
        });
    }

    @Test
    void createsRestaurantsNearRequestedCoordinateWithJitterAndClamping() {
        EvalActorsRequest request = new EvalActorsRequest(
                0, 5, 0, new EvalNearRequest(28.4595, 77.0266), 2);

        evalActorsService.createActors(request);

        assertThat(createdRestaurants).hasSize(5);
        Set<Double> lats = new HashSet<>();
        Set<Double> lngs = new HashSet<>();
        assertThat(createdRestaurants).allSatisfy(rest -> {
            assertThat(Math.abs(rest.getLatitude() - 28.4595)).isLessThanOrEqualTo(0.005);
            assertThat(Math.abs(rest.getLongitude() - 77.0266)).isLessThanOrEqualTo(0.005);
            lats.add(rest.getLatitude());
            lngs.add(rest.getLongitude());
        });
        assertThat(lats).hasSizeGreaterThan(1);
        assertThat(lngs).hasSizeGreaterThan(1);

        // Extreme coordinates must clamp cleanly inside valid geographic bounds.
        createdRestaurants.clear();
        evalActorsService.createActors(new EvalActorsRequest(
                0, 5, 0, new EvalNearRequest(89.999, 179.999), 2));
        assertThat(createdRestaurants).allSatisfy(rest -> {
            assertThat(rest.getLatitude()).isBetween(-90.0, 90.0);
            assertThat(rest.getLongitude()).isBetween(-180.0, 180.0);
        });
    }
}
