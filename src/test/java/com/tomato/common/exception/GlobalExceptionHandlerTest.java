package com.tomato.common.exception;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new FailingController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void handlesApiExceptionWithConsistentErrorBody() throws Exception {
        mockMvc.perform(get("/test/errors/api-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("Offer already expired"))
                .andExpect(jsonPath("$.path").value("/test/errors/api-conflict"));
    }

    @Test
    void handlesResponseStatusException() throws Exception {
        mockMvc.perform(get("/test/errors/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("Order missing"))
                .andExpect(jsonPath("$.path").value("/test/errors/not-found"));
    }

    @Test
    void handlesAccessDeniedAsForbidden() throws Exception {
        mockMvc.perform(get("/test/errors/forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"))
                .andExpect(jsonPath("$.path").value("/test/errors/forbidden"));
    }

    @Test
    void handlesAuthenticationExceptionAsUnauthorized() throws Exception {
        mockMvc.perform(get("/test/errors/unauthorized"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Authentication required"))
                .andExpect(jsonPath("$.path").value("/test/errors/unauthorized"));
    }

    @Test
    void handlesIllegalArgumentAndIllegalState() throws Exception {
        mockMvc.perform(get("/test/errors/bad-arg"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Invalid input"));

        mockMvc.perform(get("/test/errors/bad-state"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Invalid transition"));
    }

    @Test
    void masksUnexpectedExceptionDetails() throws Exception {
        mockMvc.perform(get("/test/errors/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("Internal Server Error"))
                .andExpect(jsonPath("$.message").value("Internal server error"))
                .andExpect(jsonPath("$.path").value("/test/errors/unexpected"));
    }

    @RestController
    @RequestMapping("/test/errors")
    static class FailingController {

        @GetMapping("/api-conflict")
        void apiConflict() {
            throw new ApiException(HttpStatus.CONFLICT, "Offer already expired");
        }

        @GetMapping("/not-found")
        void notFound() {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order missing");
        }

        @GetMapping("/forbidden")
        void forbidden() {
            throw new AccessDeniedException("sensitive role detail");
        }

        @GetMapping("/unauthorized")
        void unauthorized() {
            throw new BadCredentialsException("bad token");
        }

        @GetMapping("/bad-arg")
        void badArg() {
            throw new IllegalArgumentException("Invalid input");
        }

        @GetMapping("/bad-state")
        void badState() {
            throw new IllegalStateException("Invalid transition");
        }

        @GetMapping("/unexpected")
        void unexpected() {
            throw new RuntimeException("SQL password leak");
        }
    }
}
