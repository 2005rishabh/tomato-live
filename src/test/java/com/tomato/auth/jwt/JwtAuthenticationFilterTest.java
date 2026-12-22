package com.tomato.auth.jwt;

import com.tomato.auth.entity.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

class JwtAuthenticationFilterTest {

    private static final String SECRET = "super-secret-jwt-key-for-filter-tests-at-least-32-bytes";
    private static final Instant BASE_TIME = Instant.parse("2026-12-22T10:00:00Z");

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesValidBearerToken() throws Exception {
        JwtService jwtService = new JwtService(
                new JwtProperties(SECRET, 60), Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService);
        UUID userId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.CUSTOMER);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.isAuthenticated()).isTrue();
        assertThat(auth.getPrincipal()).isEqualTo(new JwtPrincipal(userId, Role.CUSTOMER));
        assertThat(auth.getAuthorities())
                .extracting("authority")
                .containsExactly("ROLE_CUSTOMER");
    }

    @Test
    void leavesContextEmptyWhenAuthorizationHeaderMissingOrNonBearer() throws Exception {
        JwtService jwtService = new JwtService(
                new JwtProperties(SECRET, 60), Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService);

        MockHttpServletRequest noHeader = new MockHttpServletRequest("GET", "/api/orders");
        filter.doFilter(noHeader, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MockHttpServletRequest basicHeader = new MockHttpServletRequest("GET", "/api/orders");
        basicHeader.addHeader(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz");
        filter.doFilter(basicHeader, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void clearsContextForInvalidBlankOrExpiredTokens() throws Exception {
        JwtService issuer = new JwtService(
                new JwtProperties(SECRET, 1), Clock.fixed(BASE_TIME, ZoneOffset.UTC));
        JwtService validator = new JwtService(
                new JwtProperties(SECRET, 1), Clock.fixed(BASE_TIME.plusSeconds(120), ZoneOffset.UTC));
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(validator);

        MockHttpServletRequest invalid = new MockHttpServletRequest("GET", "/api/orders");
        invalid.addHeader(HttpHeaders.AUTHORIZATION, "Bearer not.a.jwt");
        filter.doFilter(invalid, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MockHttpServletRequest blank = new MockHttpServletRequest("GET", "/api/orders");
        blank.addHeader(HttpHeaders.AUTHORIZATION, "Bearer    ");
        filter.doFilter(blank, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MockHttpServletRequest expired = new MockHttpServletRequest("GET", "/api/orders");
        expired.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + issuer.generateToken(UUID.randomUUID(), Role.RIDER));
        filter.doFilter(expired, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
