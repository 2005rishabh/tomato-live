package com.tomato.auth.jwt;

import com.tomato.auth.entity.Role;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(JwtSecurityIntegrationTest.TestEndpointConfig.class)
class JwtSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JwtProperties jwtProperties;

    @Test
    void rejectsMissingJwtWith401ErrorResponse() throws Exception {
        mockMvc.perform(get("/api/test/whoami"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Authentication required"))
                .andExpect(jsonPath("$.path").value("/api/test/whoami"));
    }

    @Test
    void rejectsMalformedWrongSecretAndBlankBearerJwtsWith401() throws Exception {
        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not.a.valid.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer    "))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        JwtService wrongKeyIssuer = new JwtService(
                new JwtProperties("different-secret-key-for-negative-test-at-least-32-bytes", 60));
        String wrongSecretToken = wrongKeyIssuer.generateToken(UUID.randomUUID(), Role.CUSTOMER);
        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongSecretToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void rejectsTamperedJwtWith401() throws Exception {
        String validToken = jwtService.generateToken(UUID.randomUUID(), Role.CUSTOMER);
        String[] parts = validToken.split("\\.");
        // Replace payload segment with a forged ADMIN role payload keeping original signature.
        String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\",\"role\":\"ADMIN\"}")
                        .getBytes(StandardCharsets.UTF_8));
        String tampered = parts[0] + "." + forgedPayload + "." + parts[2];

        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tampered))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void rejectsExpiredJwtWith401() throws Exception {
        Instant past = Instant.now().minusSeconds(3600);
        SecretKey key = Keys.hmacShaKeyFor(jwtProperties.secret().getBytes(StandardCharsets.UTF_8));
        String expiredToken = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .claim(JwtService.ROLE_CLAIM, Role.RIDER.name())
                .issuedAt(Date.from(past))
                .expiration(Date.from(past.plusSeconds(60)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();

        // Also ensure issuer built with past clock fails when validated against current time.
        String expiredViaIssuer = new JwtService(new JwtProperties(jwtProperties.secret(), 1),
                Clock.fixed(past, ZoneOffset.UTC)).generateToken(UUID.randomUUID(), Role.CUSTOMER);

        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredViaIssuer))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void acceptsValidJwtAndPopulatesPrincipal() throws Exception {
        UUID userId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.RESTAURANT);

        mockMvc.perform(get("/api/test/whoami")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.role").value("RESTAURANT"));
    }

    @TestConfiguration
    static class TestEndpointConfig {

        @RestController
        static class WhoAmIController {

            @GetMapping("/api/test/whoami")
            Map<String, String> whoAmI(@AuthenticationPrincipal JwtPrincipal principal) {
                return Map.of(
                        "userId", principal.userId().toString(),
                        "role", principal.role().name()
                );
            }
        }
    }
}
