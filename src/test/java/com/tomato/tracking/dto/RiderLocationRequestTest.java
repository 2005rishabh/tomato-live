package com.tomato.tracking.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class RiderLocationRequestTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void acceptsAllDocumentedCoordinateAliases() {
        RiderLocationRequest latLng =
                objectMapper.readValue("{\"lat\":28.4595,\"lng\":77.0266}", RiderLocationRequest.class);
        RiderLocationRequest latLon =
                objectMapper.readValue("{\"lat\":28.4595,\"lon\":77.0266}", RiderLocationRequest.class);
        RiderLocationRequest fullNames =
                objectMapper.readValue("{\"latitude\":28.4595,\"longitude\":77.0266}", RiderLocationRequest.class);
        RiderLocationRequest mixed =
                objectMapper.readValue("{\"latitude\":28.4595,\"lon\":77.0266}", RiderLocationRequest.class);

        for (RiderLocationRequest req : new RiderLocationRequest[]{latLng, latLon, fullNames, mixed}) {
            assertThat(req.latitude()).isEqualTo(28.4595);
            assertThat(req.longitude()).isEqualTo(77.0266);
            assertThat(validator.validate(req)).isEmpty();
        }
    }

    @Test
    void rejectsMissingAndOutOfRangeCoordinates() {
        RiderLocationRequest missingLng =
                objectMapper.readValue("{\"lat\":28.4595}", RiderLocationRequest.class);
        assertThat(validator.validate(missingLng)).isNotEmpty();

        RiderLocationRequest missingLat =
                objectMapper.readValue("{\"lng\":77.0266}", RiderLocationRequest.class);
        assertThat(validator.validate(missingLat)).isNotEmpty();

        assertThat(validator.validate(new RiderLocationRequest(-90.01, 77.0))).isNotEmpty();
        assertThat(validator.validate(new RiderLocationRequest(90.01, 77.0))).isNotEmpty();
        assertThat(validator.validate(new RiderLocationRequest(28.0, -180.01))).isNotEmpty();
        assertThat(validator.validate(new RiderLocationRequest(28.0, 180.01))).isNotEmpty();
    }
}
