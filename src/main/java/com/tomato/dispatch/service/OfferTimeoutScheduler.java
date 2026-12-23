package com.tomato.dispatch.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.dispatch.worker.enabled", havingValue = "true", matchIfMissing = true)
public class OfferTimeoutScheduler {

    private static final Logger log = LoggerFactory.getLogger(OfferTimeoutScheduler.class);

    private final DispatchService dispatchService;

    public OfferTimeoutScheduler(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @Scheduled(fixedDelayString = "${app.dispatch.timeout-sweep-ms:1000}")
    public void sweepExpiredOffers() {
        try {
            int expired = dispatchService.expireOverdueOffers();
            if (expired > 0) {
                log.info("Expired {} overdue rider offer(s) and triggered redispatch", expired);
            }
        } catch (RuntimeException ex) {
            log.warn("Offer timeout sweep failed", ex);
        }
    }
}
