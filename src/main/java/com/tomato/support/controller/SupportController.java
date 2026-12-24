package com.tomato.support.controller;

import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.support.dto.SupportAskRequest;
import com.tomato.support.dto.SupportAskResponse;
import com.tomato.support.service.SupportService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/ask")
    public SupportAskResponse ask(
            @AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody SupportAskRequest request
    ) {
        return supportService.ask(principal, request);
    }
}
