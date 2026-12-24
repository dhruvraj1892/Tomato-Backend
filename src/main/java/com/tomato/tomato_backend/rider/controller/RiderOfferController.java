package com.tomato.tomato_backend.rider.controller;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.dispatch.dto.RiderOffersResponse;
import com.tomato.tomato_backend.dispatch.service.RiderOfferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Rider offers", description = "Rider dispatch offers")
public class RiderOfferController {

    private final RiderOfferService riderOfferService;

    public RiderOfferController(RiderOfferService riderOfferService) {
        this.riderOfferService = riderOfferService;
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List active offers for a rider")
    public ResponseEntity<RiderOffersResponse> getOffers(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") UUID riderId
    ) {
        return ResponseEntity.ok(riderOfferService.getOffers(principal, riderId));
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Accept a rider dispatch offer")
    public ResponseEntity<Void> acceptOffer(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") UUID riderId,
            @PathVariable UUID offerId
    ) {
        riderOfferService.acceptOffer(principal, riderId, offerId);
        return ResponseEntity.noContent().build();
    }
}
