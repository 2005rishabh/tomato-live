package com.tomato.auth.jwt;

import com.tomato.auth.entity.Role;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final String SECRET = "super-secret-jwt-key-for-unit-tests-at-least-32-bytes";
    private static final Instant BASE_TIME = Instant.parse("2026-12-22T10:00:00Z");

    @Test
    void generatesTokenWithSubjectRoleIatAndExpClaims() {
        Clock fixedClock = Clock.fixed(BASE_TIME, ZoneOffset.UTC);
        JwtService jwtService = new JwtService(new JwtProperties(SECRET, 60), fixedClock);
        UUID userId = UUID.randomUUID();

        String token = jwtService.generateToken(userId, Role.RIDER);

        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        Claims claims = Jwts.parser().verifyWith(key).clock(() -> Date.from(BASE_TIME)).build()
                .parseSignedClaims(token)
                .getPayload();

        assertThat(claims.getSubject()).isEqualTo(userId.toString());
        assertThat(claims.get(JwtService.ROLE_CLAIM, String.class)).isEqualTo("RIDER");
        assertThat(claims.getIssuedAt().toInstant()).isEqualTo(BASE_TIME);
        assertThat(claims.getExpiration().toInstant()).isEqualTo(BASE_TIME.plusSeconds(3600));

        JwtPrincipal principal = jwtService.parseAndValidate(token);
        assertThat(principal.userId()).isEqualTo(userId);
        assertThat(principal.role()).isEqualTo(Role.RIDER);
    }

    @Test
    void rejectsExpiredToken() {
        JwtService issuer = new JwtService(
                new JwtProperties(SECRET, 1), Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        JwtService validator = new JwtService(
                new JwtProperties(SECRET, 1), Clock.fixed(BASE_TIME.plusSeconds(61), ZoneOffset.UTC));

        String token = issuer.generateToken(UUID.randomUUID(), Role.CUSTOMER);

        assertThatThrownBy(() -> validator.parseAndValidate(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsTokenSignedWithDifferentSecret() {
        JwtService issuer = new JwtService(
                new JwtProperties(SECRET, 60), Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        JwtService other = new JwtService(
                new JwtProperties("another-secret-jwt-key-for-unit-tests-at-least-32-bytes", 60),
                Clock.fixed(BASE_TIME, ZoneOffset.UTC));

        String token = issuer.generateToken(UUID.randomUUID(), Role.RESTAURANT);

        assertThatThrownBy(() -> other.parseAndValidate(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsMissingOrInvalidRoleClaim() {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        JwtService validator = new JwtService(
                new JwtProperties(SECRET, 60), Clock.fixed(BASE_TIME, ZoneOffset.UTC));

        String missingRole = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .issuedAt(Date.from(BASE_TIME))
                .expiration(Date.from(BASE_TIME.plusSeconds(600)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
        assertThatThrownBy(() -> validator.parseAndValidate(missingRole))
                .isInstanceOf(JwtException.class);

        String badRole = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .claim("role", "SUPER_HERO")
                .issuedAt(Date.from(BASE_TIME))
                .expiration(Date.from(BASE_TIME.plusSeconds(600)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
        assertThatThrownBy(() -> validator.parseAndValidate(badRole))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsShortOrBlankSecret() {
        assertThatThrownBy(() -> new JwtService(new JwtProperties("too-short", 60)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtService(new JwtProperties("   ", 60)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
