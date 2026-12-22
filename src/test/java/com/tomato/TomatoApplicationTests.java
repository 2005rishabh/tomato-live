package com.tomato;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class TomatoApplicationTests {

    @Autowired
    private Environment environment;

    @Test
    void contextLoads() {
    }

    @Test
    void loadsRequiredBaseProperties() {
        assertThat(environment.getProperty("spring.application.name")).isEqualTo("tomato-live");
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(environment.getProperty("spring.jpa.open-in-view")).isEqualTo("false");
        assertThat(environment.getProperty("spring.flyway.enabled")).isEqualTo("true");
        assertThat(environment.getProperty("spring.data.redis.host")).isEqualTo("localhost");
        assertThat(environment.getProperty("spring.data.redis.port")).isEqualTo("6379");
        assertThat(environment.getProperty("spring.ai.model.chat")).isEqualTo("none");
        assertThat(environment.getProperty("app.eval.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("app.dispatch.poll-ms")).isEqualTo("250");
        assertThat(environment.getProperty("app.dispatch.offer-timeout-seconds")).isEqualTo("30");
        assertThat(environment.getProperty("app.rider.location-ttl-seconds")).isEqualTo("60");
        assertThat(environment.getProperty("app.jwt.ttl-minutes")).isEqualTo("60");
    }
}
