package com.tomato.tracking.redis;

import com.redis.testcontainers.RedisContainer;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoRadiusCommandArgs;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import java.util.List;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RiderLocationRedisStoreTest {

    @SuppressWarnings("unchecked")
    @Test
    void writesGeoPointHashAndSixtySecondOnlineTtl() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        GeoOperations<String, String> geoOps = mock(GeoOperations.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForGeo()).thenReturn(geoOps);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        RiderLocationRedisStore store = new RiderLocationRedisStore(redisTemplate, 60);
        Instant now = Instant.parse("2026-12-22T12:00:00Z");

        store.recordLocation("RIDER-1", 28.4595, 77.0266, now);

        // Redis GEO Point x=longitude, y=latitude.
        ArgumentCaptor<Point> pointCaptor = ArgumentCaptor.forClass(Point.class);
        verify(geoOps).add(eq("riders:geo"), pointCaptor.capture(), eq("RIDER-1"));
        assertThat(pointCaptor.getValue().getX()).isEqualTo(77.0266);
        assertThat(pointCaptor.getValue().getY()).isEqualTo(28.4595);

        ArgumentCaptor<Map<Object, Object>> hashCaptor = ArgumentCaptor.forClass(Map.class);
        verify(hashOps).putAll(eq("rider:loc:RIDER-1"), hashCaptor.capture());
        assertThat(hashCaptor.getValue())
                .containsEntry("lat", "28.4595")
                .containsEntry("lng", "77.0266")
                .containsEntry("updated_at", "2026-12-22T12:00:00Z");

        verify(valueOps).set("rider:online:RIDER-1", "1", Duration.ofSeconds(60));
    }

    @Test
    void rejectsInvalidCoordinatesAndBlankRiderId() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        RiderLocationRedisStore store = new RiderLocationRedisStore(redisTemplate, 60);

        assertThatThrownBy(() -> store.recordLocation(" ", 28.45, 77.02, Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.recordLocation("RIDER-1", 91.0, 77.02, Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.recordLocation("RIDER-1", 28.45, -181.0, Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RiderLocationRedisStore(redisTemplate, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @SuppressWarnings("unchecked")
    @Test
    void excludesRidersWithExpiredOnlineKeyFromNearbyCandidates() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        GeoOperations<String, String> geoOps = mock(GeoOperations.class);
        when(redisTemplate.opsForGeo()).thenReturn(geoOps);

        GeoResults<GeoLocation<String>> geoResults = new GeoResults<>(List.of(
                new GeoResult<>(new GeoLocation<>("RIDER-ONLINE", new Point(77.02, 28.45)),
                        new Distance(0.5, Metrics.KILOMETERS)),
                new GeoResult<>(new GeoLocation<>("RIDER-OFFLINE", new Point(77.02, 28.45)),
                        new Distance(0.8, Metrics.KILOMETERS))
        ));
        when(geoOps.radius(eq("riders:geo"), org.mockito.ArgumentMatchers.any(Circle.class),
                org.mockito.ArgumentMatchers.any(GeoRadiusCommandArgs.class)))
                .thenReturn(geoResults);
        when(redisTemplate.hasKey("rider:online:RIDER-ONLINE")).thenReturn(true);
        when(redisTemplate.hasKey("rider:online:RIDER-OFFLINE")).thenReturn(false);

        RiderLocationRedisStore store = new RiderLocationRedisStore(redisTemplate, 60);

        assertThat(store.findNearbyOnlineRiders(28.45, 77.02, 3.0))
                .containsExactly("RIDER-ONLINE");
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class RedisIntegration {

        @Container
        static final RedisContainer REDIS = new RedisContainer("redis:8-alpine");

        @Test
        void storesGeoLocationHashAndOnlineTtlInRedis() {
            LettuceConnectionFactory factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getRedisPort());
            factory.afterPropertiesSet();
            try {
                StringRedisTemplate template = new StringRedisTemplate(factory);
                template.afterPropertiesSet();
                RiderLocationRedisStore store = new RiderLocationRedisStore(template, 60);
                Instant now = Instant.parse("2026-12-22T12:00:00Z");

                store.recordLocation("RIDER-99", 28.4595, 77.0266, now);

                assertThat(store.isOnline("RIDER-99")).isTrue();
                Long ttlSeconds = template.getExpire("rider:online:RIDER-99");
                assertThat(ttlSeconds).isNotNull().isBetween(1L, 60L);
                assertThat(store.getLatestLocation("RIDER-99"))
                        .hasValueSatisfying(loc -> {
                            assertThat(loc.latitude()).isEqualTo(28.4595);
                            assertThat(loc.longitude()).isEqualTo(77.0266);
                            assertThat(loc.updatedAt()).isEqualTo(now);
                        });
                assertThat(template.opsForGeo().position("riders:geo", "RIDER-99"))
                        .isNotEmpty();
            } finally {
                factory.destroy();
            }
        }
    }
}
