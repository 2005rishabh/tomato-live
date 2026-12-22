package com.tomato.actor.controller;

import com.tomato.actor.dto.EvalActorsRequest;
import com.tomato.actor.dto.EvalActorsResponse;
import com.tomato.actor.service.EvalActorsService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Evaluator actor provisioning hook. Only registered when {@code ENABLE_EVAL_HOOKS=true}
 * ({@code app.eval.enabled=true}).
 */
@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true")
public class EvalActorsController {

    private final EvalActorsService evalActorsService;

    public EvalActorsController(EvalActorsService evalActorsService) {
        this.evalActorsService = evalActorsService;
    }

    @PostMapping("/actors")
    public EvalActorsResponse createActors(@Valid @RequestBody EvalActorsRequest request) {
        return evalActorsService.createActors(request);
    }
}
