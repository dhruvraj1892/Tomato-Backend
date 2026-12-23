package com.tomato.tomato_backend.eval.controller;

import com.tomato.tomato_backend.eval.dto.EvalDtos.CreateActorsRequest;
import com.tomato.tomato_backend.eval.dto.EvalDtos.CreateActorsResponse;
import com.tomato.tomato_backend.eval.service.EvalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "app.eval.enabled", havingValue = "true")
@Tag(name = "Eval", description = "Evaluation actor provisioning hook (enabled via EVAL_ENABLED=true)")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    @PostMapping("/actors")
    @Operation(summary = "Provision test riders, restaurants, and customers with valid JWT tokens")
    public ResponseEntity<CreateActorsResponse> createActors(@Valid @RequestBody CreateActorsRequest request) {
        return ResponseEntity.ok(evalService.createActors(request));
    }
}
