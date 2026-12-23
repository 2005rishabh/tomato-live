package com.tomato.dispatch.service;

import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RiderDiscoveryServiceTest {

    @Test
    void expandsSearchRadiusFiltersFullRidersAndPrefersUntriedBeforeReoffering() {
        RiderLocationRedisStore locationStore = mock(RiderLocationRedisStore.class);
        RiderRepository riderRepository = mock(RiderRepository.class);
        RiderDiscoveryService service = new RiderDiscoveryService(locationStore, riderRepository, 2.0, 6.0, 2.0);

        UUID fullRiderId = UUID.randomUUID();
        UUID triedRiderId = UUID.randomUUID();
        UUID untriedRiderId = UUID.randomUUID();
        Instant now = Instant.now();

        when(locationStore.findNearbyOnlineRiders(28.45, 77.02, 2.0))
                .thenReturn(List.of(fullRiderId.toString()));
        when(locationStore.findNearbyOnlineRiders(28.45, 77.02, 4.0))
                .thenReturn(List.of(fullRiderId.toString(), triedRiderId.toString(), untriedRiderId.toString()));
        when(locationStore.findNearbyOnlineRiders(28.45, 77.02, 6.0))
                .thenReturn(List.of(fullRiderId.toString(), triedRiderId.toString(), untriedRiderId.toString()));

        when(riderRepository.findAllById(List.of(fullRiderId)))
                .thenReturn(List.of(new RiderEntity(fullRiderId, UUID.randomUUID(), 1, 1, now)));
        when(riderRepository.findAllById(List.of(fullRiderId, triedRiderId, untriedRiderId)))
                .thenReturn(List.of(
                        new RiderEntity(fullRiderId, UUID.randomUUID(), 1, 1, now),
                        new RiderEntity(triedRiderId, UUID.randomUUID(), 2, 0, now),
                        new RiderEntity(untriedRiderId, UUID.randomUUID(), 2, 1, now)
                ));

        // Must skip full rider, expand 2 -> 4 km, and prefer untriedRiderId over triedRiderId.
        assertThat(service.findBestCandidate(28.45, 77.02, Set.of(triedRiderId)))
                .contains(untriedRiderId);

        // Once BOTH eligible riders have been tried, re-offering the closest tried rider is allowed.
        assertThat(service.findBestCandidate(28.45, 77.02, Set.of(triedRiderId, untriedRiderId)))
                .contains(triedRiderId);

        verify(locationStore, org.mockito.Mockito.times(2)).findNearbyOnlineRiders(28.45, 77.02, 2.0);
        verify(locationStore, org.mockito.Mockito.times(2)).findNearbyOnlineRiders(28.45, 77.02, 4.0);
        verify(locationStore).findNearbyOnlineRiders(28.45, 77.02, 6.0);
    }

    @Test
    void returnsEmptyWhenNoOnlineEligibleRiderExistsWithinMaxRadius() {
        RiderLocationRedisStore locationStore = mock(RiderLocationRedisStore.class);
        RiderRepository riderRepository = mock(RiderRepository.class);
        RiderDiscoveryService service = new RiderDiscoveryService(locationStore, riderRepository, 2.0, 4.0, 2.0);

        UUID fullRiderId = UUID.randomUUID();
        when(locationStore.findNearbyOnlineRiders(28.45, 77.02, 2.0)).thenReturn(List.of());
        when(locationStore.findNearbyOnlineRiders(28.45, 77.02, 4.0)).thenReturn(List.of(fullRiderId.toString()));
        when(riderRepository.findAllById(List.of(fullRiderId)))
                .thenReturn(List.of(new RiderEntity(fullRiderId, UUID.randomUUID(), 2, 2, Instant.now())));

        assertThat(service.findBestCandidate(28.45, 77.02, Set.of())).isEmpty();
    }
}
