package com.tomato.tomato_backend.dispatch.service;

import com.tomato.tomato_backend.dispatch.entity.DispatchOffer;
import com.tomato.tomato_backend.dispatch.entity.DispatchOfferStatus;
import com.tomato.tomato_backend.dispatch.repository.DispatchOfferRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(name = "app.dispatch.enabled", havingValue = "true", matchIfMissing = true)
public class DispatchOfferExpiryProcessor {

    private final DispatchOfferRepository offerRepository;
    private final DispatchService dispatchService;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    public DispatchOfferExpiryProcessor(
            DispatchOfferRepository offerRepository,
            DispatchService dispatchService,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.offerRepository = offerRepository;
        this.dispatchService = dispatchService;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${app.dispatch.retry-delay-seconds:5}s")
    public void expireOffersAndRetry() {
        Instant now = clock.instant();
        List<UUID> ids = offerRepository.findByStatusAndExpiresAtLessThanEqual(DispatchOfferStatus.PENDING, now)
                .stream()
                .map(DispatchOffer::getId)
                .toList();
        for (UUID id : ids) {
            transactionTemplate.executeWithoutResult(status -> expireAndRetry(id));
        }
    }

    @Transactional
    public void expireAndRetry(UUID offerId) {
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId).orElse(null);
        Instant now = clock.instant();
        if (offer == null || offer.getStatus() != DispatchOfferStatus.PENDING || !offer.isExpiredAt(now)) {
            return;
        }
        offer.expire(now);
        dispatchService.dispatchOrder(offer.getOrderId());
    }
}
