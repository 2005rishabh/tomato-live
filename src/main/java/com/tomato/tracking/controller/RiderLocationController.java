package com.tomato.tracking.controller;

import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.tracking.dto.RiderLocationRequest;
import com.tomato.tracking.dto.RiderLocationResponse;
import com.tomato.tracking.service.RiderLocationService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
public class RiderLocationController {

    private final RiderLocationService riderLocationService;

    public RiderLocationController(RiderLocationService riderLocationService) {
        this.riderLocationService = riderLocationService;
    }

    @PostMapping("/{id}/location")
    public RiderLocationResponse updateLocation(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody RiderLocationRequest request
    ) {
        return riderLocationService.updateLocation(principal, id, request);
    }
}
