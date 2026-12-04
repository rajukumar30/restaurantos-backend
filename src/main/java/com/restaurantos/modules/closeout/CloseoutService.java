package com.restaurantos.modules.closeout;

import com.restaurantos.modules.closeout.CloseoutDto.*;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.repository.StaffBillingDao;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CloseoutService {
    private final CloseoutDao dao;
    private final TenantAccessService access;
    private final StaffBillingDao billing;

    CloseoutService(CloseoutDao dao, TenantAccessService access, StaffBillingDao billing) {
        this.dao = dao;
        this.access = access;
        this.billing = billing;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report report(UUID tenant, UUID branch, Instant from, Instant to,
                         int paymentPage, int refundPage, Authentication auth) {
        authorize(tenant, branch, auth);
        validateWindow(from, to);
        if (paymentPage < 0 || refundPage < 0 || paymentPage > 10_000 || refundPage > 10_000) {
            throw error(HttpStatus.BAD_REQUEST, "Invalid report page.");
        }
        return dao.report(tenant, branch, from, to, paymentPage, refundPage);
    }

    @Transactional
    public Refund request(UUID tenant, UUID branch, RequestRefund request, Authentication auth) {
        UUID actor = authorize(tenant, branch, auth);
        var payment = dao.lockPayment(tenant, branch, request.source(), request.paymentId());
        if (payment == null) throw error(HttpStatus.NOT_FOUND, "Confirmed payment not found in this branch.");
        Refund existing = dao.findRefund(tenant, branch, request.id(), false);
        if (existing != null) {
            if (existing.source() != request.source() || !existing.paymentId().equals(request.paymentId())
                    || existing.amountPaise() != request.amountPaise() || existing.reason() != request.reason()) {
                throw error(HttpStatus.CONFLICT, "This request ID is already in use.");
            }
            return existing;
        }
        if (request.amountPaise() > payment.amountPaise() - dao.reservedForPayment(tenant, branch, payment)) {
            throw error(HttpStatus.CONFLICT, "The refund exceeds the amount available on this payment.");
        }
        try {
            dao.insertRefund(tenant, branch, actor, request, payment);
        } catch (DuplicateKeyException duplicate) {
            throw error(HttpStatus.CONFLICT, "This request ID is already in use.");
        }
        return dao.findRefund(tenant, branch, request.id(), false);
    }

    @Transactional
    public Refund update(UUID tenant, UUID branch, UUID id, UpdateRefund request, Authentication auth) {
        UUID actor = authorize(tenant, branch, auth);
        Refund existing = dao.findRefund(tenant, branch, id, true);
        if (existing == null) throw error(HttpStatus.NOT_FOUND, "Refund request not found in this branch.");
        Status next = request.status();
        String reference = request.reference() == null ? existing.reference() : request.reference();
        if (existing.status() == next && Objects.equals(reference, existing.reference())
                && (request.completedAt() == null || request.completedAt().equals(existing.completedAt()))) return existing;
        if (existing.status() == Status.COMPLETED || existing.status() == Status.FAILED
                || next == Status.REQUESTED || existing.status() == next) {
            throw error(HttpStatus.CONFLICT, "This refund status cannot be changed.");
        }
        if (next != Status.FAILED && reference == null) {
            throw error(HttpStatus.BAD_REQUEST, "Enter the verified refund or till reference.");
        }
        if (existing.reference() != null && !existing.reference().equals(reference)) {
            throw error(HttpStatus.CONFLICT, "Use the same reference recorded when the refund was submitted.");
        }
        Instant completedAt = null;
        if (next == Status.COMPLETED) {
            completedAt = completionTime(tenant, branch, existing, request.completedAt());
        } else if (request.completedAt() != null) {
            throw error(HttpStatus.BAD_REQUEST, "Completion time is only applicable to a completed refund.");
        }
        try {
            dao.updateRefund(tenant, branch, actor, id, next, reference, completedAt);
        } catch (DuplicateKeyException duplicate) {
            throw error(HttpStatus.CONFLICT, "This refund reference is already recorded in this branch.");
        }
        return dao.findRefund(tenant, branch, id, false);
    }

    @Transactional
    public void record(UUID tenant, UUID branch, RecordObservation request, Authentication auth) {
        UUID actor = authorize(tenant, branch, auth);
        validateWindow(request.from(), request.to());
        dao.recordObservation(tenant, branch, actor, request);
    }

    private Instant completionTime(UUID tenant, UUID branch, Refund refund, Instant reportedAt) {
        Instant now = Instant.now();
        if (reportedAt == null) return now;
        var payment = dao.lockPayment(tenant, branch, refund.source(), refund.paymentId());
        if (payment == null || reportedAt.isBefore(payment.confirmedAt()) || reportedAt.isAfter(now)) {
            throw error(HttpStatus.BAD_REQUEST, "Completion time must be between payment confirmation and now.");
        }
        return reportedAt;
    }

    private UUID authorize(UUID tenant, UUID branch, Authentication auth) {
        UUID actor = access.requirePermission(auth, tenant, branch, "payments:read");
        access.requireBranchInTenant(tenant, branch);
        if (!billing.cashier(tenant, branch, actor)) {
            throw error(HttpStatus.FORBIDDEN, "Cashier, manager or owner access required.");
        }
        return actor;
    }

    private static void validateWindow(Instant from, Instant to) {
        if (!from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofHours(24)) > 0) {
            throw error(HttpStatus.BAD_REQUEST, "Choose a shift of up to 24 hours.");
        }
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
