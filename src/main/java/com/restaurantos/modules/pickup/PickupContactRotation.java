package com.restaurantos.modules.pickup;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class PickupContactRotation {
    private final PickupDao dao;
    private final String sourceKey;

    PickupContactRotation(PickupDao dao, PickupContactEncryption encryption,
                          @Value("${orvilo.pickup.contact-rotate-from-key:}") String sourceKey,
                          @Value("${orvilo.pickup.contact-rotation-cron:-}") String cron) {
        this.dao = dao;
        this.sourceKey = sourceKey;
        if (!"-".equals(cron)) encryption.requireRotationSource(sourceKey);
    }

    @Scheduled(cron = "${orvilo.pickup.contact-rotation-cron:-}", zone = "UTC")
    @Transactional
    public void rotateBatch() {
        dao.rotateContacts(sourceKey, 100);
    }
}
