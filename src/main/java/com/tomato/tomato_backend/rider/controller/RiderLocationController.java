package com.tomato.tomato_backend.rider.controller;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.rider.dto.LocationUpdateResponse;
import com.tomato.tomato_backend.rider.dto.UpdateLocationRequest;
import com.tomato.tomato_backend.rider.service.RiderLocationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider location updates")
public class RiderLocationController {

    private final RiderLocationService riderLocationService;

    public RiderLocationController(RiderLocationService riderLocationService) {
        this.riderLocationService = riderLocationService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Update a rider's current location")
    public ResponseEntity<LocationUpdateResponse> updateLocation(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") UUID riderId,
            @Valid @RequestBody UpdateLocationRequest request
    ) {
        return ResponseEntity.ok(riderLocationService.updateLocation(principal, riderId, request));
    }
}
