package com.tomato.tracking.controller;

import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtService;
import com.tomato.tracking.dto.RiderLocationRequest;
import com.tomato.tracking.dto.RiderLocationResponse;
import com.tomato.tracking.service.RiderLocationService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RiderLocationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private RiderLocationService riderLocationService;

    @Test
    void acceptsLatLngLatLonAndLatitudeLongitudeAliases() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T16:00:00Z");
        String token = jwtService.generateToken(userId, Role.RIDER);
        JwtPrincipal principal = new JwtPrincipal(userId, Role.RIDER);

        when(riderLocationService.updateLocation(eq(principal), eq(riderId), any(RiderLocationRequest.class)))
                .thenReturn(new RiderLocationResponse(riderId.toString(), 28.4595, 77.0266, now, true));

        String[] payloads = {
                "{\"lat\":28.4595,\"lng\":77.0266}",
                "{\"lat\":28.4595,\"lon\":77.0266}",
                "{\"latitude\":28.4595,\"longitude\":77.0266}"
        };

        for (String payload : payloads) {
            mockMvc.perform(post("/api/riders/" + riderId + "/location")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rider_id").value(riderId.toString()))
                    .andExpect(jsonPath("$.latitude").value(28.4595))
                    .andExpect(jsonPath("$.longitude").value(77.0266))
                    .andExpect(jsonPath("$.online").value(true));
        }

        verify(riderLocationService, org.mockito.Mockito.times(3))
                .updateLocation(eq(principal), eq(riderId), eq(new RiderLocationRequest(28.4595, 77.0266)));
    }

    @Test
    void rejectsInvalidCoordinatesUnauthenticatedWrongRoleAndOtherRider() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String riderToken = jwtService.generateToken(userId, Role.RIDER);
        String customerToken = jwtService.generateToken(UUID.randomUUID(), Role.CUSTOMER);

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":28.45,\"lng\":77.02}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":28.45,\"lng\":77.02}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":95.0,\"lng\":77.02}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":28.45}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        when(riderLocationService.updateLocation(
                eq(new JwtPrincipal(userId, Role.RIDER)), eq(riderId), any(RiderLocationRequest.class)))
                .thenThrow(new AccessDeniedException("Caller is not authorized for this resource"));

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":28.45,\"lng\":77.02}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }
}
