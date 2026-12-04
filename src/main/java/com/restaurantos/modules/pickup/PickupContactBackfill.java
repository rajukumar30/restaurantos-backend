package com.restaurantos.modules.pickup;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class PickupContactBackfill {
    private final PickupDao dao;

    PickupContactBackfill(PickupDao dao, PickupContactEncryption encryption,
                          @Value("${orvilo.pickup.contact-backfill-cron:-}") String cron) {
        this.dao = dao;
        if (!"-".equals(cron) && !encryption.writesEncrypted()) {
            throw new IllegalStateException("Pickup contact backfill requires an active write key");
        }
    }

    @Scheduled(cron = "${orvilo.pickup.contact-backfill-cron:-}", zone = "UTC")
    @Transactional
    public void migrateBatch() {
        dao.backfillContacts(100);
    }
}
