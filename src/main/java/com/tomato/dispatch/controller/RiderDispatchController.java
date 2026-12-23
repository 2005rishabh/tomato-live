package com.tomato.dispatch.controller;

import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.dispatch.dto.AcceptOfferResponse;
import com.tomato.dispatch.dto.RiderOffersResponse;
import com.tomato.dispatch.service.DispatchService;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
public class RiderDispatchController {

    private final DispatchService dispatchService;

    public RiderDispatchController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping("/{id}/offers")
    public RiderOffersResponse listOffers(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID id
    ) {
        return dispatchService.listRiderOffers(principal, id);
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    public AcceptOfferResponse acceptOffer(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID id,
            @PathVariable UUID offerId
    ) {
        return dispatchService.acceptOffer(principal, id, offerId);
    }
}
