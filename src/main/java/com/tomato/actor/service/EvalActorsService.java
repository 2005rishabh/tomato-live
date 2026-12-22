package com.tomato.actor.service;

import com.tomato.actor.dto.EvalActorsRequest;
import com.tomato.actor.dto.EvalActorsResponse;
import com.tomato.actor.dto.EvalActorsResponse.EvalActor;
import com.tomato.actor.dto.EvalActorsResponse.EvalRider;
import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtService;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class EvalActorsService {

    private final ActorService actorService;
    private final JwtService jwtService;
    private final RiderLocationRedisStore riderLocationRedisStore;

    public EvalActorsService(
            ActorService actorService,
            JwtService jwtService,
            RiderLocationRedisStore riderLocationRedisStore
    ) {
        this.actorService = actorService;
        this.jwtService = jwtService;
        this.riderLocationRedisStore = riderLocationRedisStore;
    }

    // Intentionally not @Transactional so database connections/locks are not held during Redis calls.
    public EvalActorsResponse createActors(EvalActorsRequest request) {
        String batchId = UUID.randomUUID().toString();
        double baseLat = request.near().latitude();
        double baseLng = request.near().longitude();
        Instant seededAt = Instant.now();

        List<EvalRider> riders = new ArrayList<>(request.riders());
        List<SeededRiderPosition> ridersToSeed = new ArrayList<>(request.riders());
        for (int i = 1; i <= request.riders(); i++) {
            String email = "eval-rider-" + batchId + "-" + i + "@tomato.local";
            RiderEntity rider = actorService.createRider(
                    email, UUID.randomUUID().toString(), request.riderCapacity());
            String token = jwtService.generateToken(rider.getUserId(), Role.RIDER);
            String riderId = rider.getId().toString();
            riders.add(new EvalRider(riderId, token, rider.getCapacity()));

            double latOffset = deterministicOffset(i, 7, 0.0045);
            double lngOffset = deterministicOffset(i, 13, 0.0045);
            ridersToSeed.add(new SeededRiderPosition(
                    riderId,
                    clamp(baseLat + latOffset, -90.0, 90.0),
                    clamp(baseLng + lngOffset, -180.0, 180.0)
            ));
        }

        List<EvalActor> restaurants = new ArrayList<>(request.restaurants());
        for (int i = 1; i <= request.restaurants(); i++) {
            String email = "eval-rest-" + batchId + "-" + i + "@tomato.local";
            double restLat = clamp(baseLat + deterministicOffset(i, 5, 0.0045), -90.0, 90.0);
            double restLng = clamp(baseLng + deterministicOffset(i, 8, 0.0045), -180.0, 180.0);
            RestaurantEntity restaurant = actorService.createRestaurant(
                    email, UUID.randomUUID().toString(), "Eval Restaurant " + i, restLat, restLng);
            String token = jwtService.generateToken(restaurant.getUserId(), Role.RESTAURANT);
            restaurants.add(new EvalActor(restaurant.getId().toString(), token));
        }

        List<EvalActor> customers = new ArrayList<>(request.customers());
        for (int i = 1; i <= request.customers(); i++) {
            String email = "eval-customer-" + batchId + "-" + i + "@tomato.local";
            CustomerEntity customer = actorService.createCustomer(
                    email, UUID.randomUUID().toString(), "Eval Customer " + i);
            String token = jwtService.generateToken(customer.getUserId(), Role.CUSTOMER);
            customers.add(new EvalActor(customer.getId().toString(), token));
        }

        // Seed Redis after PostgreSQL actor writes complete and before returning the response.
        for (SeededRiderPosition position : ridersToSeed) {
            riderLocationRedisStore.recordLocation(
                    position.riderId(), position.latitude(), position.longitude(), seededAt);
        }

        return new EvalActorsResponse(riders, restaurants, customers);
    }

    private static double deterministicOffset(int index, int primeStep, double maxDelta) {
        int bucket = ((index * primeStep) % 11) - 5; // -5..5
        return (bucket / 5.0) * maxDelta;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private record SeededRiderPosition(String riderId, double latitude, double longitude) {
    }
}
