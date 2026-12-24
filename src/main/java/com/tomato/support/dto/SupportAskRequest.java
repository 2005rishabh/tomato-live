package com.tomato.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record SupportAskRequest(
        @JsonProperty("order_id")
        @NotNull(message = "order_id must not be null")
        UUID orderId,

        @NotBlank(message = "question must not be blank")
        @Size(max = 500, message = "question must be at most 500 characters")
        String question
) {
}
