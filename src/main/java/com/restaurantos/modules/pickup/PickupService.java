package com.restaurantos.modules.pickup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurantos.modules.growth.service.PromotionAmounts;
import com.restaurantos.modules.gst.GstAmounts;
import com.restaurantos.modules.gst.GstDto;
import com.restaurantos.modules.pickup.PickupDto.*;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.tables.dto.PublicRestaurantDto.RestaurantMenu;
import com.restaurantos.modules.tables.dto.PublicRestaurantDto.MenuItem;
import com.restaurantos.modules.tables.service.PublicRestaurantMenuService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PickupService {
    private record Line(Choice choice, MenuItem item, long unitPrice) {}
    private record PricedQuote(List<Line> lines, Quote quote, UUID promotion, GstDto.Profile gst) {}
    private final PickupDao dao;
    private final PickupGateway gateway;
    private final PublicRestaurantMenuService menus;
    private final TenantAccessService access;
    private final TenantFeatureAccess features;
    private final ObjectMapper json;
    private final TransactionTemplate checkoutTransaction;

    PickupService(PickupDao dao, PickupGateway gateway, PublicRestaurantMenuService menus,
                  TenantAccessService access, TenantFeatureAccess features, ObjectMapper json,
                  PlatformTransactionManager transactions) {
        this.dao = dao;
        this.gateway = gateway;
        this.menus = menus;
        this.access = access;
        this.features = features;
        this.json = json;
        checkoutTransaction = new TransactionTemplate(transactions);
        checkoutTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    RestaurantMenu menu(UUID branch) {
        var settings = branch(branch, false);
        if (!settings.selfService()) {
            throw error(HttpStatus.NOT_FOUND, "This pickup QR code is unavailable.");
        }
        if (!settings.enabled() || gateway.merchant(branch) == null) {
            throw error(HttpStatus.LOCKED, "This branch has paused pickup orders.");
        }
        features.require(settings.tenantId(), "GUEST_ORDERING");
        return menus.getMenu(settings.slug(), branch).withGstExtraRate(dao.gst(settings.tenantId(), branch)
                .filter(GstDto.Profile::taxAdded).map(GstDto.Profile::rate).orElse(null));
    }

    public Checkout checkout(UUID branch, String token, CheckoutRequest request) {
        return checkout(branch, token, request, null);
    }

    Checkout checkout(UUID branch, String token, CheckoutRequest request, UUID historyAccount) {
        String tokenHash = tokenHash(token);
        String code = couponCode(request);
        if (code != null && request.expectedAmountPaise() == null) {
            throw error(HttpStatus.BAD_REQUEST, "Review the discounted quote before paying.");
        }
        String cart = request.items().stream().sorted(Comparator.comparing(Choice::itemId))
                .map(choice -> choice.itemId() + ":" + choice.quantity()).collect(Collectors.joining(","));
        // Preserve the original idempotency fingerprint for existing non-discounted checkouts.
        String cartHash = hash(code == null ? cart : cart + "|coupon:" + code);
        var merchant = gateway.merchant(branch);
        var quote = Objects.requireNonNull(checkoutTransaction.execute(status ->
                prepareQuote(branch, tokenHash, cartHash, merchant, request, historyAccount, code)));
        if (quote.paid()) return new Checkout(null, null, quote.amount(), true);
        if (quote.gatewayOrder() != null) {
            return new Checkout(merchant.keyId(), quote.gatewayOrder(), quote.amount(), false);
        }

        boolean submit = Boolean.TRUE.equals(checkoutTransaction.execute(status ->
                dao.claimPaymentSubmission(quote.id())));
        // A timeout or crash after claiming can leave an order at the provider.
        // Recover by the stable receipt instead of opening another gateway order.
        String gatewayOrder = submit
                ? gateway.createOrder(merchant, quote.id(), quote.amount(), quote.currency())
                : gateway.findOrder(merchant, quote.id(), quote.amount(), quote.currency());
        if (gatewayOrder == null) {
            throw error(HttpStatus.SERVICE_UNAVAILABLE, "Payment setup is still being verified. Try again shortly or ask restaurant staff for help.");
        }
        checkoutTransaction.executeWithoutResult(status -> dao.attachGateway(quote.id(), gatewayOrder));
        return new Checkout(merchant.keyId(), gatewayOrder, quote.amount(), false);
    }

    @Transactional(readOnly = true)
    Quote quote(UUID branch, CheckoutRequest request, UUID historyAccount) {
        var settings = openBranch(branch, false);
        return price(settings, branch, request, historyAccount, couponCode(request), false).quote();
    }

    private String couponCode(CheckoutRequest request) {
        return request.couponCode() == null ? null : request.couponCode().toUpperCase(Locale.ROOT);
    }

    private PricedQuote price(PickupDao.Branch settings, UUID branch, CheckoutRequest request, UUID historyAccount,
                              String code, boolean lock) {
        Set<UUID> unique = new HashSet<>();
        if (!request.items().stream().allMatch(item -> unique.add(item.itemId()))) {
            throw error(HttpStatus.BAD_REQUEST, "An item appeared twice in the cart.");
        }
        Map<UUID, MenuItem> available = menus.getMenu(settings.slug(), branch).categories().stream()
                .flatMap(category -> category.items().stream()).filter(MenuItem::available)
                .collect(Collectors.toMap(MenuItem::id, Function.identity()));
        List<Line> lines = request.items().stream().map(choice -> {
            var item = available.get(choice.itemId());
            if (item == null) throw error(HttpStatus.CONFLICT, "An item is sold out or has been removed. Refresh the menu.");
            return new Line(choice, item, item.price().movePointRight(2).longValueExact());
        }).toList();
        long subtotal = lines.stream().mapToLong(line -> line.unitPrice() * line.choice().quantity()).sum();
        long discount = 0;
        UUID promotion = null;
        if (code != null) {
            var coupon = dao.coupon(settings.tenantId(), branch, code, lock);
            if (coupon == null) throw error(HttpStatus.CONFLICT, "This coupon is no longer available.");
            if (!"ALL".equals(coupon.eligibility()) || coupon.perCustomerLimit() != null) {
                if (historyAccount == null) {
                    throw error(HttpStatus.BAD_REQUEST, "Verify your checkout phone number from Account to use this coupon.");
                }
                if (lock) dao.lockCouponCustomer(settings.tenantId(), request.guestPhone());
                var history = dao.couponCustomerHistory(settings.tenantId(),historyAccount,request.guestPhone());
                if (("NEW".equals(coupon.eligibility()) && (history.paidVisits() > 0 || history.newOfferReserved()))
                    || ("RETURNING".equals(coupon.eligibility()) && history.paidVisits() < coupon.minimumPriorVisits())
                    || (coupon.perCustomerLimit() != null && dao.couponCustomerUses(settings.tenantId(),coupon.id(),
                        historyAccount,request.guestPhone()) >= coupon.perCustomerLimit())) {
                    throw error(HttpStatus.BAD_REQUEST, "Coupon eligibility or customer usage limit not met.");
                }
            }
            var subtotalRupees = BigDecimal.valueOf(subtotal, 2);
            if (subtotalRupees.compareTo(coupon.minimum()) < 0) {
                throw error(HttpStatus.BAD_REQUEST, "Minimum order amount for this coupon was not met.");
            }
            discount = PromotionAmounts.discount(
                    coupon.type(),coupon.value(),coupon.maxDiscount(),subtotalRupees).movePointRight(2).longValueExact();
            if (discount <= 0) throw error(HttpStatus.BAD_REQUEST, "This coupon does not discount the current cart.");
            promotion = coupon.id();
        }
        long amount = subtotal - discount;
        if (amount < 100) throw error(HttpStatus.BAD_REQUEST, "The pickup order total must be at least ₹1.");
        var gst = dao.gst(settings.tenantId(), branch).orElse(null);
        long tax = gst != null && gst.taxAdded() ? GstAmounts.added(amount, gst.rate()).tax() : 0;
        return new PricedQuote(lines, new Quote(subtotal,discount,amount + tax,code,tax),promotion,gst);
    }

    private PickupDao.CheckoutRow prepareQuote(UUID branch, String tokenHash, String cartHash,
                 PickupGateway.Merchant merchant, CheckoutRequest request, UUID historyAccount, String code) {
        dao.lockCheckoutToken(tokenHash);
        var existing = dao.checkout(tokenHash, true);
        if (existing != null) return reuseQuote(existing, branch, cartHash, merchant, request);
        var contact = requireContact(request);
        var settings = openBranch(branch, true);
        var priced = price(settings, branch, request, historyAccount, code, true);
        var quote = priced.quote();
        if (request.expectedAmountPaise() != null && quote.amountPaise() != request.expectedAmountPaise()) {
            throw error(HttpStatus.CONFLICT, "Your total changed. Review the new quote before paying.");
        }
        UUID id = UUID.randomUUID();
        if (!dao.insert(id, settings.tenantId(), branch, tokenHash, cartHash, merchant.keyId(),
                quote.amountPaise(), contact, orderNotes(request), historyAccount)) {
            return reuseQuote(dao.checkout(tokenHash, true), branch, cartHash, merchant, request);
        }
        if (priced.gst() != null) dao.setGst(id, priced.gst().id(), quote.gstPaise());
        if (priced.promotion() != null && !dao.reserveCoupon(settings.tenantId(), branch, id, priced.promotion(),
                code, quote.discountPaise())) {
            throw error(HttpStatus.CONFLICT, "This coupon is no longer available.");
        }
        priced.lines().forEach(line -> dao.insertItem(id, line.item().id(), line.item().name(),
                line.choice().quantity(), line.unitPrice(), line.item().prepTimeMinutes()));
        dao.ensurePaymentAttempt(id);
        return dao.checkout(tokenHash, false);
    }

    private PickupDao.CheckoutRow reuseQuote(PickupDao.CheckoutRow row, UUID branch, String cartHash,
                                      PickupGateway.Merchant merchant, CheckoutRequest request) {
        if (!row.branchId().equals(branch) || !row.cartHash().equals(cartHash)) {
            throw error(HttpStatus.CONFLICT, "This checkout belongs to a different cart.");
        }
        if (row.paid()) return row;
        var settings = openBranch(branch, true);
        if (merchant == null || !row.merchantKey().equals(merchant.keyId())) {
            throw error(HttpStatus.CONFLICT, "Payment settings changed. Contact the restaurant about this checkout.");
        }
        if (request.couponCode() == null) {
            dao.updateGuestDetails(settings.tenantId(), branch, row.id(), requireContact(request), orderNotes(request));
        }
        dao.ensurePaymentAttempt(row.id());
        return row;
    }

    private static String orderNotes(CheckoutRequest request) {
        return request.notes() == null || request.notes().isBlank() ? null : request.notes().strip();
    }

    private static Contact requireContact(CheckoutRequest request) {
        if (request.guestName() == null || request.guestName().isBlank()
                || request.guestPhone() == null || !request.guestPhone().matches("\\+91[6-9][0-9]{9}")) {
            throw error(HttpStatus.BAD_REQUEST, "Enter your name and a valid Indian mobile number.");
        }
        return new Contact(request.guestName().strip(), request.guestPhone());
    }

    void webhook(UUID branch, byte[] raw, String signature) {
        var merchant = gateway.merchant(branch);
        if (merchant == null || !gateway.validWebhook(merchant, raw, signature)) {
            throw error(HttpStatus.UNAUTHORIZED, "Invalid payment notification.");
        }
        try {
            var event = json.readTree(raw);
            if (!"payment.captured".equals(event.path("event").asText())) return;
            recordCaptured(branch, merchant, event.path("payload").path("payment").path("entity"));
        } catch (IOException invalid) {
            throw error(HttpStatus.BAD_REQUEST, "Invalid payment notification.");
        }
    }

    Order verify(UUID branch, String token, String paymentId) {
        var checkout = dao.checkout(tokenHash(token), false);
        if (checkout == null || !checkout.branchId().equals(branch)) {
            throw error(HttpStatus.NOT_FOUND, "Pickup checkout not found.");
        }
        if (checkout.paid()) return track(branch, token);
        if (paymentId != null && !paymentId.matches("pay_[A-Za-z0-9]{1,64}")) {
            throw error(HttpStatus.BAD_REQUEST, "Invalid payment reference.");
        }
        var merchant = gateway.merchant(branch);
        if (merchant != null && checkout.merchantKey().equals(merchant.keyId())) {
            if (paymentId == null) {
                reconcile(branch, merchant, checkout);
            } else if (checkout.gatewayOrder() != null) {
                var payment = gateway.payment(merchant, paymentId);
                if (payment != null && paymentId.equals(payment.path("id").asText())
                        && checkout.gatewayOrder().equals(payment.path("order_id").asText())) {
                    recordCaptured(branch, merchant, payment);
                }
            }
        }
        return track(branch, token);
    }

    private void reconcile(UUID branch, PickupGateway.Merchant merchant, PickupDao.CheckoutRow checkout) {
        // Coordinate browser refreshes and reconnects across application instances.
        if (!dao.claimReconciliation(checkout.id())) return;
        String providerOrder = checkout.gatewayOrder();
        if (providerOrder == null) {
            providerOrder = gateway.findOrder(merchant, checkout.id(), checkout.amount(), checkout.currency());
            if (providerOrder == null) return;
            String recovered = providerOrder;
            checkoutTransaction.executeWithoutResult(status -> dao.attachGateway(checkout.id(), recovered));
        }
        var payments = gateway.orderPayments(merchant, providerOrder);
        for (JsonNode payment : payments) {
            if (providerOrder.equals(payment.path("order_id").asText())) {
                recordCaptured(branch, merchant, payment);
            }
        }
    }

    private void recordCaptured(UUID branch, PickupGateway.Merchant merchant, JsonNode payment) {
        String order = payment.path("order_id").asText();
        String id = payment.path("id").asText();
        String currency = payment.path("currency").asText();
        var amountNode = payment.path("amount");
        if (!"captured".equals(payment.path("status").asText()) || !currency.matches("[A-Z]{3}")
                || !order.matches("order_[A-Za-z0-9]{1,64}") || !id.matches("pay_[A-Za-z0-9]{1,64}")
                || !amountNode.isIntegralNumber() || !amountNode.canConvertToLong() || amountNode.asLong() <= 0) {
            return;
        }
        long amount = amountNode.asLong();
        checkoutTransaction.executeWithoutResult(status -> {
            dao.capture(branch, merchant.keyId(), order, id, amount, currency);
            dao.recordCaptureCheck(branch, merchant.keyId(), order, id, amount, currency);
        });
    }

    List<PaymentReview> paymentReview(UUID tenant, UUID branch, Authentication auth) {
        access.requirePermission(auth, tenant, branch, "payments:read");
        access.requireBranchInTenant(tenant, branch);
        return dao.paymentReview(tenant, branch);
    }

    Order track(UUID branch, String token) {
        var order = dao.tracking(branch, tokenHash(token));
        if (order == null) throw error(HttpStatus.NOT_FOUND, "Pickup checkout not found.");
        return order;
    }

    List<String> board(UUID branch) {
        requireSelfService(branch);
        return dao.readyNumbers(branch);
    }

    Settings settings(UUID tenant, UUID branch, Authentication auth) {
        access.requirePermission(auth, tenant, branch, "branch:manage");
        var configuration = branch(branch, false);
        if (!configuration.tenantId().equals(tenant) || !configuration.selfService()) throw error(HttpStatus.NOT_FOUND, "Branch not found.");
        return new Settings(configuration.enabled(), gateway.merchant(branch) != null);
    }

    @Transactional
    public Settings configure(UUID tenant, UUID branch, boolean enabled, Authentication auth) {
        branch(branch, true);
        var current = settings(tenant, branch, auth);
        if (enabled) {
            features.require(tenant, "GUEST_ORDERING");
            if (!current.paymentsConfigured()) throw error(HttpStatus.CONFLICT, "Payment setup is required for this branch.");
        }
        dao.enable(tenant, branch, enabled);
        return new Settings(enabled, current.paymentsConfigured());
    }

    List<Order> queue(UUID tenant, UUID branch, String pickupNumber, Authentication auth) {
        access.requirePermission(auth, tenant, branch, "kitchen:operate");
        access.requireBranchInTenant(tenant, branch);
        requireSelfService(branch);
        if (pickupNumber == null) return dao.orders(tenant, branch, false, false);
        String value = pickupNumber.trim();
        if (!value.matches("(?i)#?P?[0-9]{1,19}")) {
            throw error(HttpStatus.BAD_REQUEST, "Enter a pickup number such as P042.");
        }
        long number;
        try {
            number = Long.parseLong(value.replaceFirst("(?i)^#?P?", ""));
        } catch (NumberFormatException e) {
            throw error(HttpStatus.BAD_REQUEST, "Enter a pickup number such as P042.");
        }
        if (number == 0) throw error(HttpStatus.BAD_REQUEST, "Enter a pickup number such as P042.");
        return dao.findPaidOrder(tenant, branch, number);
    }

    @Transactional
    public List<Order> orders(UUID tenant, UUID branch, boolean collected, Authentication auth) {
        UUID actor = access.requirePermission(auth, tenant, branch, "orders:read");
        access.requireBranchInTenant(tenant, branch);
        requireSelfService(branch);
        boolean includeContact = access.hasPermission(actor, tenant, branch, "pickup:contact:read");
        var orders = dao.orders(tenant, branch, collected, includeContact);
        if (includeContact) dao.auditContacts(actor, tenant, branch, orders);
        return orders;
    }

    void advance(UUID tenant, UUID branch, UUID item, String next, Authentication auth) {
        access.requirePermission(auth, tenant, branch, "kitchen:operate");
        access.requireBranchInTenant(tenant, branch);
        requireSelfService(branch);
        String expected = switch (next) {
            case "READY" -> "PREPARING";
            case "COLLECTED" -> "READY";
            default -> throw error(HttpStatus.BAD_REQUEST, "Invalid pickup status.");
        };
        if (!dao.advance(tenant, branch, item, expected, next) && !dao.itemHasStatus(tenant, branch, item, next)) {
            throw error(HttpStatus.CONFLICT, "This item changed. Refresh the pickup queue.");
        }
    }

    private void requireSelfService(UUID branch) {
        if (!branch(branch, false).selfService()) throw error(HttpStatus.NOT_FOUND, "Self-service is unavailable at this restaurant.");
    }

    private PickupDao.Branch openBranch(UUID branch, boolean lock) {
        var settings = branch(branch, lock);
        if (!settings.selfService()) {
            throw error(HttpStatus.NOT_FOUND, "This pickup QR code is unavailable.");
        }
        if (!settings.enabled() || gateway.merchant(branch) == null) {
            throw error(HttpStatus.LOCKED, "This branch has paused pickup orders.");
        }
        features.require(settings.tenantId(), "GUEST_ORDERING");
        return settings;
    }

    private PickupDao.Branch branch(UUID branch, boolean lock) {
        var settings = dao.branch(branch, lock);
        if (settings == null) throw error(HttpStatus.NOT_FOUND, "Branch not found.");
        return settings;
    }

    private static String tokenHash(String token) {
        if (token == null || !token.matches("[0-9a-f]{64}")) throw error(HttpStatus.BAD_REQUEST, "Invalid pickup session.");
        return hash(token);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseStatusException error(HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }
}
