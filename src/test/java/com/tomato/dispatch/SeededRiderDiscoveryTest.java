package com.tomato.dispatch;

import com.redis.testcontainers.RedisContainer;
import com.tomato.actor.dto.EvalActorsRequest;
import com.tomato.actor.dto.EvalActorsResponse;
import com.tomato.actor.dto.EvalNearRequest;
import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.service.ActorService;
import com.tomato.actor.service.EvalActorsService;
import com.tomato.auth.jwt.JwtProperties;
import com.tomato.auth.jwt.JwtService;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoRadiusCommandArgs;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SeededRiderDiscoveryTest {

    @SuppressWarnings("unchecked")
    @Test
    void dispatchDiscoveryFindsSeededRidersBeforeAnyLocationPingAndSkipsOfflineRiders() {
        Map<String, Point> geoMembers = new HashMap<>();
        Map<String, Map<Object, Object>> hashes = new HashMap<>();
        Set<String> onlineKeys = new HashSet<>();

        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        GeoOperations<String, String> geoOps = mock(GeoOperations.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForGeo()).thenReturn(geoOps);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        when(geoOps.add(eq(RiderLocationRedisStore.RIDERS_GEO_KEY), any(Point.class), anyString()))
                .thenAnswer(inv -> {
                    geoMembers.put(inv.getArgument(2), inv.getArgument(1));
                    return 1L;
                });
        doAnswer(inv -> {
            hashes.put(inv.getArgument(0), new HashMap<>(inv.getArgument(1)));
            return null;
        }).when(hashOps).putAll(anyString(), any(Map.class));
        doAnswer(inv -> {
            onlineKeys.add(inv.getArgument(0));
            return null;
        }).when(valueOps).set(anyString(), eq("1"), eq(Duration.ofSeconds(60)));
        when(redisTemplate.hasKey(anyString()))
                .thenAnswer(inv -> onlineKeys.contains(inv.getArgument(0)));
        when(geoOps.radius(
                eq(RiderLocationRedisStore.RIDERS_GEO_KEY),
                any(Circle.class),
                any(GeoRadiusCommandArgs.class)
        )).thenAnswer(inv -> {
            Circle circle = inv.getArgument(1);
            List<GeoResult<GeoLocation<String>>> matches = new ArrayList<>();
            for (Map.Entry<String, Point> entry : geoMembers.entrySet()) {
                double distKm = haversineKm(
                        circle.getCenter().getY(), circle.getCenter().getX(),
                        entry.getValue().getY(), entry.getValue().getX()
                );
                if (distKm <= circle.getRadius().getValue()) {
                    matches.add(new GeoResult<>(
                            new GeoLocation<>(entry.getKey(), entry.getValue()),
                            new Distance(distKm)
                    ));
                }
            }
            return new GeoResults<>(matches);
        });

        RiderLocationRedisStore store = new RiderLocationRedisStore(redisTemplate, 60);
        EvalActorsService evalService = new EvalActorsService(
                mockActorService(),
                new JwtService(new JwtProperties("dispatch-discovery-test-secret-at-least-32-bytes", 60)),
                store
        );

        EvalActorsResponse response = evalService.createActors(
                new EvalActorsRequest(3, 1, 1, new EvalNearRequest(28.4595, 77.0266), 2));
        List<String> seededIds = response.riders().stream().map(EvalActorsResponse.EvalRider::id).toList();

        // All 3 seeded riders must be discoverable before any explicit location ping.
        List<String> discovered = store.findNearbyOnlineRiders(28.4595, 77.0266, 2.0);
        assertThat(discovered).containsExactlyInAnyOrderElementsOf(seededIds);
        assertThat(hashes).hasSize(3);

        // Once one rider's online TTL key expires, discovery must exclude that rider.
        onlineKeys.remove(RiderLocationRedisStore.onlineKey(seededIds.get(0)));
        assertThat(store.findNearbyOnlineRiders(28.4595, 77.0266, 2.0))
                .containsExactlyInAnyOrder(seededIds.get(1), seededIds.get(2));
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class RedisIntegration {

        @Container
        static final RedisContainer REDIS = new RedisContainer("redis:8-alpine");

        @Test
        void redisGeoDiscoveryFindsEvalSeededRidersBeforeFirstPing() {
            LettuceConnectionFactory factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getRedisPort());
            factory.afterPropertiesSet();
            try {
                StringRedisTemplate template = new StringRedisTemplate(factory);
                template.afterPropertiesSet();
                RiderLocationRedisStore store = new RiderLocationRedisStore(template, 60);
                EvalActorsService evalService = new EvalActorsService(
                        mockActorService(),
                        new JwtService(new JwtProperties("dispatch-discovery-redis-secret-at-least-32-bytes", 60)),
                        store
                );

                EvalActorsResponse response = evalService.createActors(
                        new EvalActorsRequest(3, 1, 1, new EvalNearRequest(28.4595, 77.0266), 2));
                List<String> seededIds = response.riders().stream().map(EvalActorsResponse.EvalRider::id).toList();

                assertThat(store.findNearbyOnlineRiders(28.4595, 77.0266, 2.0))
                        .containsExactlyInAnyOrderElementsOf(seededIds);

                template.delete(RiderLocationRedisStore.onlineKey(seededIds.get(0)));
                assertThat(store.findNearbyOnlineRiders(28.4595, 77.0266, 2.0))
                        .containsExactlyInAnyOrder(seededIds.get(1), seededIds.get(2));
            } finally {
                factory.destroy();
            }
        }
    }

    private static ActorService mockActorService() {
        ActorService actorService = mock(ActorService.class);
        when(actorService.createRider(anyString(), anyString(), anyInt()))
                .thenAnswer(inv -> new RiderEntity(
                        UUID.randomUUID(), UUID.randomUUID(), inv.getArgument(2), 0, Instant.now()));
        when(actorService.createRestaurant(anyString(), anyString(), anyString(), anyDouble(), anyDouble()))
                .thenAnswer(inv -> new RestaurantEntity(
                        UUID.randomUUID(), UUID.randomUUID(), inv.getArgument(2),
                        inv.getArgument(3), inv.getArgument(4), Instant.now()));
        when(actorService.createCustomer(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> new CustomerEntity(
                        UUID.randomUUID(), UUID.randomUUID(), inv.getArgument(2), Instant.now()));
        return actorService;
    }

    private static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
