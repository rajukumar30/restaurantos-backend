package com.restaurantos.modules.orders.service.impl;

import com.restaurantos.modules.orders.dto.BillReceiptDto.*;
import com.restaurantos.modules.orders.repository.BillReceiptDao;
import com.restaurantos.modules.orders.repository.BillReceiptDao.ReceiptData;
import com.restaurantos.modules.orders.service.BillReceiptService;
import com.restaurantos.modules.orders.service.VisitBillingAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.time.Duration;
import java.net.URI;
import java.util.*;

@Service
public class BillReceiptServiceImpl implements BillReceiptService {
    private final BillReceiptDao dao;
    private final BillReceiptRenderer renderer;
    private final VisitBillingAccess access;
    private final SecureRandom random = new SecureRandom();
    private final String publicBaseUrl;
    private final Duration ttl;

    public BillReceiptServiceImpl(BillReceiptDao dao, BillReceiptRenderer renderer, VisitBillingAccess access,
                                  @Value("${restaurantos.receipts.public-base-url:}") String publicBaseUrl,
                                  @Value("${restaurantos.receipts.ttl-hours:48}") int ttlHours) {
        this.dao = dao; this.renderer = renderer; this.access = access; this.publicBaseUrl = publicBaseUrl;
        if (ttlHours < 1 || ttlHours > 168) throw new IllegalArgumentException("Receipt TTL must be 1 to 168 hours");
        this.ttl = Duration.ofHours(ttlHours);
    }

    @Override @Transactional
    public ReceiptLink issue(UUID tenantId, UUID visitId, UUID branchId, Authentication auth) {
        access.requireStaff(tenantId, branchId, auth);
        requirePublicOrigin();
        requirePaidVisit(tenantId,visitId,branchId);
        dao.deleteExistingLinks(tenantId, visitId);
        return createLink(tenantId,visitId,null);
    }

    @Override @Transactional
    public ReceiptLink issueGuest(UUID tenant,UUID visit,UUID branch) {
        requirePublicOrigin();
        requirePaidVisit(tenant,visit,branch);
        return createGuestLink(tenant,visit,null);
    }

    @Override @Transactional
    public ReceiptLink issuePickup(UUID branch,String guestToken) {
        requirePublicOrigin();
        if (guestToken==null || !guestToken.matches("[a-f0-9]{64}")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Receipt unavailable");
        }
        var pickup=dao.lockPaidPickup(branch,hash(guestToken));
        if (pickup==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Receipt unavailable");
        return createGuestLink(pickup.tenant(),null,pickup.order());
    }

    private void requirePublicOrigin() {
        try {
            URI origin=URI.create(publicBaseUrl);
            if ("https".equals(origin.getScheme())&&origin.getHost()!=null&&origin.getUserInfo()==null
                &&origin.getQuery()==null&&origin.getFragment()==null
                &&(origin.getPath().isEmpty()||"/".equals(origin.getPath()))) return;
        } catch (IllegalArgumentException ignored) { /* A malformed origin cannot be shared. */ }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Public receipt URL not configured");
    }

    private void requirePaidVisit(UUID tenant,UUID visit,UUID branch) {
        String status=dao.lockVisitStatus(tenant,visit,branch);
        if(status==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Bill not found");
        if(!List.of("PAID","CLOSED").contains(status))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Receipt available only after confirmed payment");
        if(!dao.hasConfirmedPayment(tenant,branch,visit))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"No confirmed payment found");
    }

    private ReceiptLink createGuestLink(UUID tenant,UUID visit,UUID pickup) {
        if (dao.activeLinks(visit,pickup)>=12)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Use a receipt link you already created or try again after it expires.");
        return createLink(tenant,visit,pickup);
    }

    private ReceiptLink createLink(UUID tenant,UUID visit,UUID pickup) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        Instant expiresAt=Instant.now().plus(ttl);
        dao.insertLink(hash(token),tenant,visit,pickup,expiresAt);
        return new ReceiptLink(publicBaseUrl.replaceAll("/+$","")+"/api/v1/public/receipts/"+token+".pdf",expiresAt);
    }

    @Override @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReceiptDownload download(String token) throws Exception {
        if (token == null || !token.matches("[a-f0-9]{64}"))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Receipt not found");
        ReceiptData receipt = dao.findValidReceipt(hash(token));
        if (receipt == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Receipt unavailable");
        var items=dao.items(receipt);
        var total=dao.total(receipt);
        var invoice=dao.invoice(receipt);
        if (invoice != null) return new ReceiptDownload(invoice.number(),
            renderer.renderInvoice(invoice,receipt.billNumber(),receipt.tableName(),items,receipt.pickupId()!=null));
        byte[] pdf=receipt.pickupId()!=null
            ? renderer.render(receipt.billNumber(),receipt.tableName(),items,total,true)
            : renderer.render(receipt.billNumber(),receipt.tableName(),items,total);
        return new ReceiptDownload(receipt.billNumber(),pdf);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
