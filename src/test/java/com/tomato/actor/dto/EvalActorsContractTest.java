package com.tomato.actor.dto;

import com.tomato.actor.dto.EvalActorsResponse.EvalActor;
import com.tomato.actor.dto.EvalActorsResponse.EvalRider;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class EvalActorsContractTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void deserializesContractRequestShape() {
        String json = """
                {
                  "riders": 100,
                  "restaurants": 10,
                  "customers": 100,
                  "near": {
                    "lat": 28.4595,
                    "lng": 77.0266
                  },
                  "rider_capacity": 2
                }
                """;

        EvalActorsRequest request = objectMapper.readValue(json, EvalActorsRequest.class);

        assertThat(request.riders()).isEqualTo(100);
        assertThat(request.restaurants()).isEqualTo(10);
        assertThat(request.customers()).isEqualTo(100);
        assertThat(request.near().latitude()).isEqualTo(28.4595);
        assertThat(request.near().longitude()).isEqualTo(77.0266);
        assertThat(request.riderCapacity()).isEqualTo(2);
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void serializesExactResponseKeysWithoutExtraFields() {
        EvalActorsResponse response = new EvalActorsResponse(
                List.of(new EvalRider("RIDER-1", "jwt-r", 2)),
                List.of(new EvalActor("REST-1", "jwt-rest")),
                List.of(new EvalActor("CUSTOMER-1", "jwt-c"))
        );

        JsonNode root = objectMapper.valueToTree(response);

        assertThat(root.propertyNames()).containsExactlyInAnyOrder("riders", "restaurants", "customers");
        assertThat(root.get("riders").get(0).propertyNames())
                .containsExactlyInAnyOrder("id", "token", "capacity");
        assertThat(root.get("restaurants").get(0).propertyNames())
                .containsExactlyInAnyOrder("id", "token");
        assertThat(root.get("customers").get(0).propertyNames())
                .containsExactlyInAnyOrder("id", "token");
    }

    @ParameterizedTest
    @CsvSource({
            "lat, lng",
            "lat, lon",
            "lat, longitude",
            "latitude, lng",
            "latitude, lon",
            "latitude, longitude"
    })
    void acceptsAllCoordinateAliasesInNearDto(String latKey, String lngKey) {
        String json = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {
                    "%s": 28.4595,
                    "%s": 77.0266
                  },
                  "rider_capacity": 2
                }
                """.formatted(latKey, lngKey);

        EvalActorsRequest request = objectMapper.readValue(json, EvalActorsRequest.class);

        assertThat(request.near().latitude()).isEqualTo(28.4595);
        assertThat(request.near().longitude()).isEqualTo(77.0266);
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void rejectsInvalidCountsMissingNearAndOutOfRangeCoordinates() {
        EvalActorsRequest missingNear = new EvalActorsRequest(1, 1, 1, null, 2);
        assertThat(validator.validate(missingNear)).isNotEmpty();

        EvalActorsRequest negativeRiders = new EvalActorsRequest(
                -1, 1, 1, new EvalNearRequest(28.45, 77.02), 2);
        assertThat(validator.validate(negativeRiders)).isNotEmpty();

        EvalActorsRequest zeroCapacity = new EvalActorsRequest(
                1, 1, 1, new EvalNearRequest(28.45, 77.02), 0);
        assertThat(validator.validate(zeroCapacity)).isNotEmpty();

        EvalActorsRequest badCoords = new EvalActorsRequest(
                1, 1, 1, new EvalNearRequest(95.0, 185.0), 2);
        assertThat(validator.validate(badCoords)).hasSize(2);
    }
}
