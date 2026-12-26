package com.restaurantos.modules.realtime.service.impl;

import com.restaurantos.modules.realtime.dto.RealtimeEvent;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class RealtimeEventPublisherImpl implements RealtimeEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(RealtimeEventPublisherImpl.class);
    private final SimpMessagingTemplate messaging;

    public RealtimeEventPublisherImpl(SimpMessagingTemplate messaging) {
        this.messaging = messaging;
    }

    @Override
    public void publishAfterCommit(RealtimeEvent event) {
        publish(event, "orders");
    }

    @Override
    public void publishServiceRequestAfterCommit(RealtimeEvent event) {
        publish(event, "service-requests");
    }

    @Override
    public void publishBillingAfterCommit(RealtimeEvent event) {
        publish(event, "billing");
    }

    @Override
    public void publishMenuAfterCommit(RealtimeEvent event) { publish(event, "menu"); }

    @Override public void publishFloorAfterCommit(RealtimeEvent event){publish(event,"floor");}

    private void publish(RealtimeEvent event, String topic) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive())
            throw new IllegalStateException("Realtime events must be registered inside a transaction");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    messaging.convertAndSend("/topic/tenants/" + event.tenantId()
                            + "/branches/" + event.branchId() + "/" + topic, event);
                    // Floor invalidation contains no customer or payment details.
                    if ("orders".equals(topic)||"billing".equals(topic)||"service-requests".equals(topic)){
                        messaging.convertAndSend("/topic/tenants/"+event.tenantId()+"/branches/"+event.branchId()+"/floor",
                            new RealtimeEvent(event.eventId(),"FLOOR_CHANGED",event.tenantId(),event.branchId(),event.resourceId(),1,event.occurredAt(),java.util.Map.of()));
                    }
                    if (("billing".equals(topic)||"orders".equals(topic)) && event.payload().containsKey("tableId")) {
                        messaging.convertAndSend("/topic/guest/tables/"+event.payload().get("tableId")+"/bill",
                            new RealtimeEvent(event.eventId(),"BILL_CHANGED",event.tenantId(),event.branchId(),java.util.UUID.fromString(event.payload().get("tableId")),1,event.occurredAt(),java.util.Map.of()));
                    }
                    if ("menu".equals(topic)) {
                        messaging.convertAndSend("/topic/guest/branches/" + event.branchId() + "/menu", event);
                    }
                    if ("service-requests".equals(topic) && event.payload().containsKey("tableId")) {
                        var tableId = java.util.UUID.fromString(event.payload().get("tableId"));
                        messaging.convertAndSend("/topic/guest/tables/" + tableId + "/service-requests",
                            new RealtimeEvent(event.eventId(), "SERVICE_REQUESTS_CHANGED", event.tenantId(),
                                event.branchId(), tableId, 1, event.occurredAt(), java.util.Map.of()));
                    }
                    if ("orders".equals(topic)) {
                        messaging.convertAndSend("/topic/tenants/" + event.tenantId()
                                + "/branches/" + event.branchId() + "/billing", event);
                        messaging.convertAndSend("/topic/guest/orders/" + event.resourceId(), event);
                    }
                } catch (RuntimeException ex) {
                    // The database has committed; do not turn a successful mutation into an HTTP error.
                    log.error("Realtime delivery failed eventId={} topic={} errorType={}",
                        event.eventId(), topic, ex.getClass().getSimpleName());
                }
            }
        });
    }
}
