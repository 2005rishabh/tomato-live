package com.tomato.auth.config;

import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtService;
import com.tomato.auth.service.AuthorizationService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoleAndOwnershipAuthorizationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private AuthorizationService authorizationService;

    @Test
    void enforcesRoleMatrixAcrossAllProtectedContractRoutes() throws Exception {
        String customer = "Bearer " + jwtService.generateToken(UUID.randomUUID(), Role.CUSTOMER);
        String restaurant = "Bearer " + jwtService.generateToken(UUID.randomUUID(), Role.RESTAURANT);
        String rider = "Bearer " + jwtService.generateToken(UUID.randomUUID(), Role.RIDER);
        String admin = "Bearer " + jwtService.generateToken(UUID.randomUUID(), Role.ADMIN);

        // POST /api/orders -> CUSTOMER only (empty payload fails validation with 400 after passing security)
        mockMvc.perform(post("/api/orders").header(HttpHeaders.AUTHORIZATION, customer)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/orders").header(HttpHeaders.AUTHORIZATION, restaurant)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/orders").header(HttpHeaders.AUTHORIZATION, rider)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/orders").header(HttpHeaders.AUTHORIZATION, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());

        // POST /api/support/ask -> CUSTOMER only (empty payload fails validation with 400 after passing security)
        mockMvc.perform(post("/api/support/ask").header(HttpHeaders.AUTHORIZATION, customer)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/support/ask").header(HttpHeaders.AUTHORIZATION, restaurant)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/support/ask").header(HttpHeaders.AUTHORIZATION, rider)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/support/ask").header(HttpHeaders.AUTHORIZATION, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());

        // Rider endpoints -> RIDER or ADMIN only (non-UUID path IDs return 400 after passing security)
        for (String path : new String[]{
                "/api/riders/RIDER-1/location",
                "/api/riders/RIDER-1/offers/OFFER-1/accept"
        }) {
            mockMvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, rider)
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
            mockMvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, admin)
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
            mockMvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, customer)
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
            mockMvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, restaurant)
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        }

        mockMvc.perform(get("/api/riders/RIDER-1/offers").header(HttpHeaders.AUTHORIZATION, rider))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/riders/RIDER-1/offers").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/riders/RIDER-1/offers").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/riders/RIDER-1/offers").header(HttpHeaders.AUTHORIZATION, restaurant))
                .andExpect(status().isForbidden());
    }

    @Test
    void enforcesSelfOrAdminOwnershipForActors() {
        UUID riderA = UUID.randomUUID();
        UUID riderB = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();

        assertThatCode(() -> authorizationService.requireSelfOrAdmin(new JwtPrincipal(riderA, Role.RIDER), riderA))
                .doesNotThrowAnyException();
        assertThatCode(() -> authorizationService.requireSelfOrAdmin(new JwtPrincipal(adminId, Role.ADMIN), riderA))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> authorizationService.requireSelfOrAdmin(new JwtPrincipal(riderB, Role.RIDER), riderA))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireRoleAndSelfOrAdmin(
                new JwtPrincipal(riderA, Role.CUSTOMER), Role.RIDER, riderA))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void enforcesOrderParticipantAndCustomerOwnership() {
        UUID customerA = UUID.randomUUID();
        UUID customerB = UUID.randomUUID();
        UUID restaurantA = UUID.randomUUID();
        UUID restaurantB = UUID.randomUUID();
        UUID riderA = UUID.randomUUID();
        UUID riderB = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();

        // Support/customer-only ownership
        assertThatCode(() -> authorizationService.requireCustomerOwnership(
                new JwtPrincipal(customerA, Role.CUSTOMER), customerA)).doesNotThrowAnyException();
        assertThatThrownBy(() -> authorizationService.requireCustomerOwnership(
                new JwtPrincipal(customerB, Role.CUSTOMER), customerA)).isInstanceOf(AccessDeniedException.class);

        // Order lookup/tracking participant checks
        assertThatCode(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(customerA, Role.CUSTOMER), customerA, restaurantA, riderA))
                .doesNotThrowAnyException();
        assertThatCode(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(restaurantA, Role.RESTAURANT), customerA, restaurantA, riderA))
                .doesNotThrowAnyException();
        assertThatCode(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(riderA, Role.RIDER), customerA, restaurantA, riderA))
                .doesNotThrowAnyException();
        assertThatCode(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(adminId, Role.ADMIN), customerA, restaurantA, riderA))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(customerB, Role.CUSTOMER), customerA, restaurantA, riderA))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(restaurantB, Role.RESTAURANT), customerA, restaurantA, riderA))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(riderB, Role.RIDER), customerA, restaurantA, riderA))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireOrderParticipantOrAdmin(
                new JwtPrincipal(riderA, Role.RIDER), customerA, restaurantA, null))
                .isInstanceOf(AccessDeniedException.class);
    }
}
