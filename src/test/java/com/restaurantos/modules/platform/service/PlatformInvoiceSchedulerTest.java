package com.restaurantos.modules.platform.service;

import com.restaurantos.modules.platform.repository.PlatformInvoiceDao;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.mockito.Mockito.*;

class PlatformInvoiceSchedulerTest {
    private final PlatformInvoiceDao dao=mock(PlatformInvoiceDao.class);
    private final PlatformInvoiceService service=mock(PlatformInvoiceService.class);

    @Test void disabledSchedulerDoesNotQueryDatabase() {
        new PlatformInvoiceScheduler(dao,service,false).runDaily();
        verifyNoInteractions(dao,service);
    }

    @Test void dueMonthlySubscriptionIsIssuedOnce() {
        LocalDate today=LocalDate.now(ZoneOffset.UTC);
        UUID id=UUID.randomUUID();
        when(dao.dueCandidates(today)).thenReturn(List.of(Map.of(
            "id",id,"startsOn",today,"billingCycle","MONTHLY")));
        new PlatformInvoiceScheduler(dao,service,true).runDaily();
        verify(service).issue(id,today);
    }

    @Test void failureLogsOnlyTheSubscriptionAndErrorType() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        UUID id = UUID.randomUUID();
        when(dao.dueCandidates(today)).thenReturn(List.of(Map.of(
            "id", id, "startsOn", today, "billingCycle", "MONTHLY")));
        when(service.issue(id, today)).thenThrow(
            new IllegalStateException("synthetic@example.invalid payment ref synthetic_001"));

        Logger logger = (Logger) LoggerFactory.getLogger(PlatformInvoiceScheduler.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        logger.addAppender(captured);
        try {
            new PlatformInvoiceScheduler(dao, service, true).runDaily();
            ILoggingEvent failure = captured.list.getFirst();
            assertEquals("Automatic invoice issuance failed subscriptionId=" + id
                + " errorType=IllegalStateException", failure.getFormattedMessage());
            assertNull(failure.getThrowableProxy());
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    @Test void upcomingRenewalIsInvoicedSevenDaysEarly() {
        LocalDate today=LocalDate.now(ZoneOffset.UTC);
        LocalDate renewal=today.plusDays(7);
        UUID id=UUID.randomUUID();
        when(dao.dueCandidates(today)).thenReturn(List.of(Map.of(
            "id",id,"startsOn",renewal.minusMonths(1),"billingCycle","MONTHLY")));
        new PlatformInvoiceScheduler(dao,service,true).runDaily();
        verify(service).issue(id,renewal);
    }

    @Test void noInvoiceOutsideBillingAnniversary() {
        LocalDate today=LocalDate.now(ZoneOffset.UTC);
        UUID id=UUID.randomUUID();
        when(dao.dueCandidates(today)).thenReturn(List.of(Map.of(
            "id",id,"startsOn",today.minusDays(1),"billingCycle","MONTHLY")));
        new PlatformInvoiceScheduler(dao,service,true).runDaily();
        verifyNoInteractions(service);
    }
}
