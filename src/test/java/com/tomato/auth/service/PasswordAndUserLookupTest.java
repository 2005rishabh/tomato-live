package com.tomato.auth.service;

import com.tomato.auth.config.PasswordConfig;
import com.tomato.auth.entity.Role;
import com.tomato.auth.entity.UserEntity;
import com.tomato.auth.repository.UserRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PasswordAndUserLookupTest {

    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private UserLookupService userLookupService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        passwordEncoder = new PasswordConfig().passwordEncoder();
        userLookupService = new UserLookupService(userRepository, passwordEncoder);
    }

    @Test
    void hashesAndVerifiesPasswordsWithBcrypt() {
        String hash = userLookupService.hashPassword("s3cr3t-pass!");

        assertThat(hash).isNotEqualTo("s3cr3t-pass!");
        assertThat(hash).startsWith("$2");
        assertThat(userLookupService.verifyPassword("s3cr3t-pass!", hash)).isTrue();
        assertThat(userLookupService.verifyPassword("wrong-pass", hash)).isFalse();
        assertThat(userLookupService.verifyPassword(null, hash)).isFalse();
    }

    @Test
    void rejectsBlankPasswordWhenHashing() {
        assertThatThrownBy(() -> userLookupService.hashPassword("   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void looksUpUserByNormalizedEmailAndMapsRoleAuthority() {
        UUID userId = UUID.randomUUID();
        String hash = userLookupService.hashPassword("pw");
        UserEntity user = new UserEntity(userId, "alice@example.com", hash, Role.CUSTOMER, Instant.now());
        when(userRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.of(user));

        UserDetails details = userLookupService.loadUserByUsername("  Alice@Example.COM ");

        assertThat(details.getUsername()).isEqualTo(userId.toString());
        assertThat(details.getPassword()).isEqualTo(hash);
        assertThat(details.getAuthorities())
                .extracting("authority")
                .containsExactly("ROLE_CUSTOMER");
    }

    @Test
    void throwsUsernameNotFoundForUnknownEmail() {
        when(userRepository.findByEmailIgnoreCase("missing@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userLookupService.loadUserByUsername("missing@example.com"))
                .isInstanceOf(UsernameNotFoundException.class);
    }

    @Test
    void findsUserById() {
        UUID userId = UUID.randomUUID();
        UserEntity user = new UserEntity(userId, "rider@example.com", "$2a$10$hash", Role.RIDER, Instant.now());
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        assertThat(userLookupService.findById(userId)).contains(user);
    }
}
