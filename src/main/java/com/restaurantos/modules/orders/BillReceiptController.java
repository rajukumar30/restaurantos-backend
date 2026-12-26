package com.restaurantos.modules.orders;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.dining.service.DiningSessionService;
import org.springframework.transaction.annotation.Transactional;
import com.restaurantos.modules.orders.dto.BillReceiptDto.*;
import com.restaurantos.modules.orders.service.BillReceiptService;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
public class BillReceiptController {
    private final BillReceiptService service;
    private final DiningSessionService dining;
    public BillReceiptController(BillReceiptService service,DiningSessionService dining) {
        this.service = service;
        this.dining = dining;
    }

    @PostMapping("/api/v1/tenants/{tenantId}/bills/{visitId}/receipt-link")
    public ResponseEntity<ApiResponse<ReceiptLink>> issue(@PathVariable UUID tenantId, @PathVariable UUID visitId,
                                                           @RequestParam UUID branchId, Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success("Secure receipt link created",
                service.issue(tenantId, visitId, branchId, authentication)));
    }

    @Transactional
    @PostMapping("/api/v1/public/qr/{qr}/visit/receipt-link")
    public ResponseEntity<ApiResponse<ReceiptLink>> issueGuest(@PathVariable String qr,
            @RequestHeader(value="X-Dining-Session",required=false) String token) {
        var scope=dining.require(qr,token,false,false).scope();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success("Secure receipt link created",
                service.issueGuest(scope.tenant(),scope.visit(),scope.branch())));
    }

    @PostMapping("/api/v1/public/pickup/{branch}/receipt-link")
    public ResponseEntity<ApiResponse<ReceiptLink>> issuePickup(@PathVariable UUID branch,
            @RequestHeader(value="X-Pickup-Token",required=false) String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success("Secure receipt link created",
                service.issuePickup(branch,token)));
    }

    @GetMapping(value="/api/v1/public/receipts/{token}.pdf", produces=MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> download(@PathVariable String token) throws Exception {
        ReceiptDownload receipt = service.download(token);
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + receipt.billNumber().replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf\"")
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header("Referrer-Policy","no-referrer")
            .contentType(MediaType.APPLICATION_PDF)
            .body(receipt.pdf());
    }
}
