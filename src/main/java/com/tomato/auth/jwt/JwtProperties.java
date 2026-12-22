package com.tomato.auth.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.jwt")
public record JwtProperties(String secret, long ttlMinutes) {

    public JwtProperties {
        if (ttlMinutes <= 0) {
            ttlMinutes = 60;
        }
    }
}
