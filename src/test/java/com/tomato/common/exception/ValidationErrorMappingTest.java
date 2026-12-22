package com.tomato.common.exception;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ValidationErrorMappingTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ValidatedController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void mapsMethodArgumentNotValidToConsistentBadRequest() throws Exception {
        mockMvc.perform(post("/test/validate/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"latitude\":120.0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message", containsString("name:")))
                .andExpect(jsonPath("$.message", containsString("latitude:")))
                .andExpect(jsonPath("$.path").value("/test/validate/body"));
    }

    @Test
    void mapsMalformedJsonToBadRequest() throws Exception {
        mockMvc.perform(post("/test/validate/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Malformed request body"))
                .andExpect(jsonPath("$.path").value("/test/validate/body"));
    }

    @Test
    void mapsMissingHeaderToBadRequest() throws Exception {
        mockMvc.perform(post("/test/validate/header"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Missing required header: Idempotency-Key"));
    }

    @Test
    void mapsMissingParameterAndTypeMismatchToBadRequest() throws Exception {
        mockMvc.perform(get("/test/validate/param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Missing required parameter: count"));

        mockMvc.perform(get("/test/validate/param").param("count", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Invalid value for parameter: count"));
    }

    @Test
    void mapsMethodParameterValidationToBadRequest() throws Exception {
        mockMvc.perform(get("/test/validate/param").param("count", "-5"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message", containsString("count:")));
    }

    @Test
    void mapsConstraintViolationExceptionToBadRequest() throws Exception {
        mockMvc.perform(get("/test/validate/constraint"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Validation failed"));
    }

    record SampleRequest(
            @NotBlank(message = "must not be blank") String name,
            @DecimalMin(value = "-90.0", message = "must be >= -90")
            @DecimalMax(value = "90.0", message = "must be <= 90")
            double latitude
    ) {
    }

    @RestController
    @RequestMapping("/test/validate")
    static class ValidatedController {

        @PostMapping("/body")
        void body(@Valid @RequestBody SampleRequest request) {
        }

        @PostMapping("/header")
        void header(@RequestHeader("Idempotency-Key") String key) {
        }

        @GetMapping("/param")
        void param(@RequestParam @Positive(message = "must be positive") int count) {
        }

        @GetMapping("/constraint")
        void constraint() {
            throw new ConstraintViolationException(Set.of());
        }
    }
}
