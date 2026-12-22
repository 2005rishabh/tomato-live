package com.tomato.common;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import static org.assertj.core.api.Assertions.assertThat;

class HibernateSchemaModeTest {

    private static final Pattern DDL_AUTO_PATTERN = Pattern.compile(
            "ddl-auto\\s*[:=]\\s*([\\w-]+)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<String> ALLOWED_MODES = Set.of("validate", "none");

    @Test
    void allApplicationConfigsUseOnlyValidateOrNoneForHibernateDdlAuto() throws Exception {
        Resource[] configs = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:application*.{yml,yaml,properties}");
        assertThat(configs).isNotEmpty();

        boolean foundBaseConfig = false;
        for (Resource config : configs) {
            String content = config.getContentAsString(StandardCharsets.UTF_8);
            Matcher matcher = DDL_AUTO_PATTERN.matcher(content);
            while (matcher.find()) {
                String mode = matcher.group(1).toLowerCase();
                assertThat(ALLOWED_MODES)
                        .as("Config %s uses disallowed ddl-auto mode: %s", config.getFilename(), mode)
                        .contains(mode);
                if ("application.yml".equals(config.getFilename())) {
                    foundBaseConfig = true;
                }
            }
        }

        assertThat(foundBaseConfig)
                .as("Base application.yml must explicitly set spring.jpa.hibernate.ddl-auto to validate or none")
                .isTrue();
    }
}
