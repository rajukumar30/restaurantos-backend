package com.restaurantos.modules.orders.service.impl;

import com.restaurantos.modules.dining.repository.DiningDao;
import com.restaurantos.modules.dining.service.DiningSessionService;
import com.restaurantos.modules.floor.dto.FloorDto.FloorAction;
import com.restaurantos.modules.floor.repository.FloorDao;
import com.restaurantos.modules.floor.service.impl.FloorServiceImpl;
import com.restaurantos.modules.orders.dto.OrderDto.UpdateOrderStatusRequest;
import com.restaurantos.modules.service.ServiceRequestController;
import com.restaurantos.modules.service.dto.ServiceRequestDto.CreateRequest;
import com.restaurantos.modules.service.dto.ServiceRequestDto.UpdateRequest;
import com.restaurantos.modules.service.repository.ServiceRequestDao;
import com.restaurantos.modules.service.service.impl.ServiceRequestServiceImpl;
import com.restaurantos.modules.orders.BillReceiptController;
import com.restaurantos.modules.orders.CheckoutController;
import com.restaurantos.modules.orders.dto.CheckoutDto.*;
import com.restaurantos.modules.orders.repository.BillReceiptDao;
import com.restaurantos.modules.orders.repository.CheckoutDao;
import com.restaurantos.modules.orders.repository.OrderQueryDao;
import com.restaurantos.modules.orders.repository.OrderPlacementDao;
import com.restaurantos.modules.staff.dto.StaffOperationsDto.KitchenStatusRequest;
import com.restaurantos.modules.staff.repository.StaffOperationsDao;
import com.restaurantos.modules.staff.service.impl.StaffOperationsServiceImpl;
import com.restaurantos.modules.orders.service.VisitBillingAccess;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.repository.StaffBillingDao;
import com.restaurantos.modules.staff.repository.TenantAccessDao;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]1):[0-9]+/isolated")
class SharedVisitBillPostgresTest {
    private static final BigDecimal ROUND_ONE = new BigDecimal("70.00");
    private static final BigDecimal ROUND_TWO = new BigDecimal("125.00");
    private static final BigDecimal TOTAL = new BigDecimal("195.00");
    private final DriverManagerDataSource source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"),"orvilo","test");
    private final JdbcTemplate jdbc = new JdbcTemplate(source);
    private final TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    private final UUID tenant=UUID.randomUUID(), branch=UUID.randomUUID(), otherBranch=UUID.randomUUID();
    private final UUID table=UUID.randomUUID(), otherTable=UUID.randomUUID(), visit=UUID.randomUUID(), menu=UUID.randomUUID();
    private final String qr=table.toString(), otherQr=otherTable.toString();

    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(System.getenv("ORVILO_TEST_DATABASE"),"orvilo","test").load().migrate();
    }

    @ParameterizedTest
    @ValueSource(strings = {"CASH", "UPI", "CARD"})
    void twoParticipantsAndStaffShareOneBalanceAndReceipt(String method) throws Exception {
        seed();
        var features=mock(TenantFeatureAccess.class);
        var access=new TenantAccessService(new TenantAccessDao(jdbc));
        var layers=new VisitBillingAccess(access,new StaffBillingDao(jdbc),features);
        var checkout=new CheckoutServiceImpl(new CheckoutDao(jdbc),layers,access,features,mock(RealtimeEventPublisher.class));
        var dining=new DiningSessionService(new DiningDao(jdbc),access,features,new BCryptPasswordEncoder());
        var guest=new CheckoutController(checkout,dining);
        var receiptService=new BillReceiptServiceImpl(new BillReceiptDao(jdbc),new BillReceiptRenderer(),layers,"https://example.invalid",48);
        var receipts=new BillReceiptController(receiptService,dining);
        var cashier=staff("CASHIER",branch);
        var owner=staff("OWNER",null);
        var kitchen=staff("KITCHEN",branch);

        String first=session(visit,true,false),second=session(visit,true,false),unknown=session(visit,false,false);
        String expired=session(visit,true,true);
        UUID previousVisit=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number,status,closed_at)
                VALUES(?,?,?,?,?,'CLOSED',NOW())
                """,previousVisit,tenant,branch,table,previousVisit.toString());
        String previous=session(previousVisit,true,false);
        UUID firstOrder=round("Round 1",ROUND_ONE,"Dosa",first);
        assertEquals(ROUND_ONE,tx.execute(s->guest.current(qr,first)).getBody().data().bill().due());
        UUID secondOrder=round("Round 2",ROUND_TWO,"Rice",second);
        var firstView=tx.execute(s->guest.guest(qr,firstOrder,first));
        var secondView=tx.execute(s->guest.guest(qr,secondOrder,second));
        assertEquals("no-store", firstView.getHeaders().getCacheControl());
        assertEquals(TOTAL,firstView.getBody().data().bill().due());
        assertEquals(firstView.getBody().data(),secondView.getBody().data());
        assertEquals(2,firstView.getBody().data().items().size());

        for (String denied : new String[]{null,unknown,expired,previous}) {
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                    () -> tx.execute(s->guest.current(qr,denied))).getStatusCode());
        }
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> tx.execute(s->guest.current(otherQr,second))).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> tx.execute(s->guest.guest(qr,UUID.randomUUID(),second))).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> checkout.detail(tenant,otherBranch,visit,cashier)).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> checkout.detail(tenant,otherBranch,visit,owner)).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> receipts.issue(tenant,visit,branch,kitchen)).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> tx.execute(s->receipts.issue(tenant,visit,branch,owner))).getStatusCode());

        assertEquals(TOTAL,tx.execute(s->guest.currentCheckout(qr,0L,second)).data().bill().due());
        String reference="CASH".equals(method)?null:"transaction-"+UUID.randomUUID();
        var confirm=new Confirm(branch,UUID.randomUUID(),TOTAL,method,reference);
        var settled=tx.execute(s->checkout.confirm(tenant,visit,confirm,cashier));
        assertEquals("PAID",settled.bill().status());
        assertEquals(TOTAL,settled.bill().paid());
        assertEquals(0,settled.bill().due().signum());
        assertEquals(settled,tx.execute(s->checkout.confirm(tenant,visit,confirm,owner)));
        assertEquals(settled,tx.execute(s->guest.current(qr,first)).getBody().data());
        assertEquals(settled,guest.detail(tenant,visit,branch,owner).getBody().data());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM table_bill_payments WHERE visit_id=?",Integer.class,visit));
        assertEquals(2,jdbc.queryForObject("""
                SELECT COUNT(*) FROM restaurant_order_payments WHERE order_id IN (?,?)
                """,Integer.class,firstOrder,secondOrder));

        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
                () -> tx.execute(s->receipts.issueGuest(otherQr,first))).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
                () -> tx.execute(s->receipts.issueGuest(qr,unknown))).getStatusCode());
        var guestLink=tx.execute(s->receipts.issueGuest(qr,first));
        String guestReceipt=receiptToken(guestLink.getBody().data().url());
        assertEquals("no-store",guestLink.getHeaders().getCacheControl());
        assertNotNull(receipts.download(guestReceipt).getBody());
        var feedback=new com.restaurantos.modules.growth.repository.GuestFeedbackDao(jdbc);
        assertTrue(feedback.submit(hash(guestReceipt),5,"First review"));
        assertTrue(feedback.submit(hash(guestReceipt),1,"Duplicate"));
        assertEquals("First review",jdbc.queryForObject(
                "SELECT comment FROM customer_feedback WHERE tenant_id=? AND visit_id=?",String.class,tenant,visit));

        String original=receiptToken(tx.execute(s->receipts.issue(tenant,visit,branch,cashier)).getBody().data().url());
        var link=tx.execute(s->receipts.issue(tenant,visit,branch,owner));
        assertEquals("no-store",link.getHeaders().getCacheControl());
        String replaced=receiptToken(link.getBody().data().url());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> receipts.download(original)).getStatusCode());
        assertFalse(feedback.submit(hash(guestReceipt),4,"Replaced link"));
        var pdf=receipts.download(replaced);
        assertEquals("no-store",pdf.getHeaders().getCacheControl());
        try(var document=Loader.loadPDF(pdf.getBody())) {
            String printed=new PDFTextStripper().getText(document);
            assertTrue(printed.contains("Dosa") && printed.contains("Rice"));
            assertTrue(printed.contains("TOTAL PAID: INR 195.00"));
        }
        tx.executeWithoutResult(status -> {
            jdbc.update("UPDATE restaurant_order_payments SET amount=amount+1 WHERE order_id=?",firstOrder);
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                    () -> receipts.download(replaced)).getStatusCode());
            status.setRollbackOnly();
        });
        jdbc.update("UPDATE bill_receipt_links SET expires_at=NOW()-INTERVAL '1 second' WHERE visit_id=?",visit);
        assertFalse(feedback.submit(hash(replaced),4,"Expired link"));
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> receipts.download(replaced)).getStatusCode());
    }

    @Test
    void kitchenSnapshotsKeepItemsAndNotesAndRepeatedHandoffsHaveOneSideEffect() throws Exception {
        seed();
        var features=mock(TenantFeatureAccess.class);
        var access=new TenantAccessService(new TenantAccessDao(jdbc));
        var events=mock(RealtimeEventPublisher.class);
        var kitchenOps=new StaffOperationsServiceImpl(new StaffOperationsDao(jdbc),access,features,events);
        var kitchen=staff("KITCHEN",branch);
        var reader=new OrderQueryServiceImpl(new OrderQueryDao(jdbc),access,features,events);
        UUID order=round("Kitchen 1",ROUND_ONE,"Dosa",session(visit,true,false));
        String notes="No onions. Serve sauce separately.";
        jdbc.update("UPDATE restaurant_orders SET status='NEW',notes=? WHERE id=?",notes,order);
        jdbc.update("""
                INSERT INTO restaurant_branch_service_settings(tenant_id,branch_id,service_mode)
                VALUES(?,?,'KITCHEN_MANAGED')
                """,tenant,branch);
        var incoming=reader.listLive(tenant,branch,kitchen).getFirst();
        assertEquals("NEW",incoming.status());
        assertEquals(notes,incoming.notes());
        assertEquals("Dosa × 1",incoming.itemsSummary());

        for (String status : java.util.List.of("ACCEPTED","PREPARING","READY")) {
            var request=new KitchenStatusRequest(branch,status);
            assertEquals(status,tx.execute(s->kitchenOps.kitchenStatus(tenant,order,request,kitchen)).get("status"));
            assertEquals(status,tx.execute(s->kitchenOps.kitchenStatus(tenant,order,request,kitchen)).get("status"));
            var snapshot=reader.listLive(tenant,branch,kitchen).getFirst();
            assertEquals(status,snapshot.status());
            assertEquals(notes,snapshot.notes());
            assertEquals(incoming.itemsSummary(),snapshot.itemsSummary());
        }
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
                ()->tx.execute(s->kitchenOps.kitchenStatus(tenant,order,new KitchenStatusRequest(branch,"ACCEPTED"),kitchen))).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
                ()->tx.execute(s->kitchenOps.kitchenServed(tenant,order,new KitchenStatusRequest(otherBranch,"SERVED"),kitchen))).getStatusCode());
        var handoff=new KitchenStatusRequest(branch,"SERVED");
        assertEquals("SERVED",tx.execute(s->kitchenOps.kitchenServed(tenant,order,handoff,kitchen)).get("status"));
        assertEquals("SERVED",tx.execute(s->kitchenOps.kitchenServed(tenant,order,handoff,kitchen)).get("status"));
        assertEquals(1,jdbc.queryForObject(
                "SELECT count(*) FROM restaurant_order_service_events WHERE order_id=? AND event_type='KITCHEN_HANDOFF_SERVED'",
                Integer.class,order));
        verify(events,times(4)).publishAfterCommit(any());

        var history=reader.list(tenant,branch,kitchen).getFirst();
        assertEquals("SERVED",history.status());
        assertEquals(notes,history.notes());
        assertEquals(incoming.itemsSummary(),history.itemsSummary());
        var recovered=new OrderQueryServiceImpl(new OrderQueryDao(jdbc),access,features,events);
        assertEquals(history,recovered.listLive(tenant,branch,kitchen).getFirst());
    }

    @Test
    void waiterReceivesRequestsServesAndResetsOnlyTheCurrentVisit() throws Exception {
        seed();
        var features=mock(TenantFeatureAccess.class);
        var access=new TenantAccessService(new TenantAccessDao(jdbc));
        var events=mock(RealtimeEventPublisher.class);
        var kitchen=staff("KITCHEN",branch);
        var waiter=staff("WAITER",branch);
        var cashier=staff("CASHIER",branch);
        var dining=new DiningSessionService(new DiningDao(jdbc),access,features,new BCryptPasswordEncoder());
        var orders=new OrderQueryServiceImpl(new OrderQueryDao(jdbc),access,features,events);
        var service=new ServiceRequestServiceImpl(new ServiceRequestDao(jdbc),access,features,events);
        var guest=new ServiceRequestController(service,dining);
        var floor=new FloorServiceImpl(new FloorDao(jdbc),access,features,events);
        var billing=new CheckoutServiceImpl(new CheckoutDao(jdbc),
                new VisitBillingAccess(access,new StaffBillingDao(jdbc),features),access,features,events);
        String token=session(visit,true,false);
        UUID previous=UUID.randomUUID(), oldRequest=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number,status,closed_at)
                VALUES(?,?,?,?,?,'CLOSED',now())
                """,previous,tenant,branch,table,previous.toString());
        jdbc.update("""
                INSERT INTO service_requests(id,tenant_id,branch_id,table_id,visit_id,request_type)
                VALUES(?,?,?,?,?,'CUTLERY')
                """,oldRequest,tenant,branch,table,previous);

        UUID request=tx.execute(s->guest.create(qr,new CreateRequest("WATER","Two glasses"),token)).data().id();
        assertEquals(request,service.staffList(tenant,branch,waiter).getFirst().id());
        assertEquals(1,floor.snapshot(tenant,branch,waiter).tables().stream()
                .filter(t->t.tableId().equals(table)).findFirst().orElseThrow().requests());
        assertEquals(request,floor.detail(tenant,branch,table,waiter).requests().getFirst().id());
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
                ()->service.staffList(tenant,otherBranch,waiter)).getStatusCode());
        for(String target:java.util.List.of("ON_THE_WAY","COMPLETED")){
            for(int attempt=0;attempt<2;attempt++){
                assertEquals(target,tx.execute(s->service.update(tenant,request,branch,new UpdateRequest(target),waiter)).status());
            }
        }
        assertTrue(service.staffList(tenant,branch,waiter).isEmpty());

        UUID order=round("Waiter 1",ROUND_ONE,"Dosa",token);
        jdbc.update("UPDATE restaurant_orders SET status='READY' WHERE id=?",order);
        assertEquals(1,floor.detail(tenant,branch,table,waiter).table().ready());
        var served=new UpdateOrderStatusRequest(branch,"SERVED");
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
                ()->tx.execute(s->orders.updateStatus(tenant,order,served,kitchen))).getStatusCode());
        assertEquals("SERVED",tx.execute(s->orders.updateStatus(tenant,order,served,waiter)).status());
        assertEquals("SERVED",tx.execute(s->orders.updateStatus(tenant,order,served,waiter)).status());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM restaurant_order_service_events WHERE order_id=? AND event_type='WAITER_CONFIRMED_SERVED'",Integer.class,order));
        assertEquals(1,floor.detail(tenant,branch,table,waiter).table().served());

        UUID cleaning=tx.execute(s->guest.create(qr,new CreateRequest("CLEANING",null),token)).data().id();
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,()->tx.execute(s->
                floor.action(tenant,table,new FloorAction(branch,"COMPLETE_CLEANING",visit,null),waiter))).getStatusCode());
        billingReady(billing,cashier);
        assertEquals("PAID",floor.detail(tenant,branch,table,waiter).table().visitStatus());
        jdbc.update("UPDATE table_visits SET floor_grace_until=NOW()-INTERVAL '1 second' WHERE id=?",visit);
        assertNotNull(tx.execute(s->floor.action(tenant,table,new FloorAction(branch,"START_CLEANING",visit,null),waiter)).cleaningStartedAt());
        assertNull(tx.execute(s->floor.action(tenant,table,new FloorAction(branch,"COMPLETE_CLEANING",visit,null),waiter)).visitId());
        assertTrue(floor.detail(tenant,branch,table,waiter).requests().isEmpty());
        assertEquals("CANCELLED",jdbc.queryForObject("SELECT status FROM service_requests WHERE id=?",String.class,cleaning));
        assertEquals("REQUESTED",jdbc.queryForObject("SELECT status FROM service_requests WHERE id=?",String.class,oldRequest));
        verify(events,times(5)).publishServiceRequestAfterCommit(any());
    }

    @Test
    void prepaymentReleasesOnlyItsOwnRoundAndKeepsTheTableOpen() throws Exception {
        seed();
        var features=mock(TenantFeatureAccess.class);
        var access=new TenantAccessService(new TenantAccessDao(jdbc));
        var events=mock(RealtimeEventPublisher.class);
        var dao=new CheckoutDao(jdbc);
        var checkout=new CheckoutServiceImpl(dao,new VisitBillingAccess(access,new StaffBillingDao(jdbc),features),access,features,events);
        var placement=new OrderPlacementDao(jdbc);
        var orders=new OrderQueryServiceImpl(new OrderQueryDao(jdbc),access,features,events);
        var kitchenOps=new StaffOperationsServiceImpl(new StaffOperationsDao(jdbc),access,features,events);
        var dining=new DiningSessionService(new DiningDao(jdbc),access,features,new BCryptPasswordEncoder());
        var guest=new CheckoutController(checkout,dining);
        var cashier=staff("CASHIER",branch);
        var kitchen=staff("KITCHEN",branch);
        var waiter=staff("WAITER",branch);
        var tableScope=placement.findActiveTable(qr).getFirst();

        var postpaid=UUID.randomUUID();
        assertEquals("NEW",placement.createOrder(postpaid,"Postpaid",tableScope,visit,"Guest",null,null,ROUND_ONE,null,null));
        jdbc.update("DELETE FROM restaurant_orders WHERE id=?",postpaid);
        dao.merchant(tenant,branch,new Merchant("fixture@bank","Fixture",true));
        String sessionToken=session(visit,true,false);
        UUID first=UUID.randomUUID(),second=UUID.randomUUID();
        assertEquals("AWAITING_PAYMENT",placement.createOrder(first,"Prepaid 1",tableScope,visit,"Guest",null,null,ROUND_ONE,null,null));
        assertEquals("AWAITING_PAYMENT",placement.createOrder(second,"Prepaid 2",tableScope,visit,"Guest",null,null,ROUND_TWO,null,null));
        assertEquals(2,tx.execute(t->guest.current(qr,sessionToken)).getBody().data().pendingRounds().size());
        assertTrue(orders.listLive(tenant,branch,kitchen).isEmpty());
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
                ()->tx.execute(t->kitchenOps.kitchenStatus(tenant,first,new KitchenStatusRequest(branch,"PREPARING"),kitchen))).getStatusCode());
        var payment=new Confirm(branch,UUID.randomUUID(),ROUND_ONE,"CASH",null);
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,
                ()->tx.execute(t->checkout.confirmRound(tenant,visit,first,payment,kitchen))).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
                ()->tx.execute(t->checkout.confirmRound(tenant,visit,second,payment,cashier))).getStatusCode());
        var bill=tx.execute(t->checkout.confirmRound(tenant,visit,first,payment,cashier));
        assertEquals("OPEN",bill.bill().status());
        assertEquals(ROUND_TWO,bill.bill().due());
        assertEquals(second,bill.pendingRounds().getFirst().orderId());
        assertEquals(first,orders.listLive(tenant,branch,kitchen).getFirst().id());
        tx.execute(t->checkout.confirmRound(tenant,visit,first,payment,cashier));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM restaurant_order_payments WHERE order_id=?",Integer.class,first));
        verify(events,times(1)).publishAfterCommit(any());
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
                ()->tx.execute(t->checkout.confirmRound(tenant,visit,second,payment,cashier))).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,assertThrows(ResponseStatusException.class,
                ()->tx.execute(t->checkout.finishPaidVisit(tenant,branch,visit,cashier))).getStatusCode());
        for(String status:java.util.List.of("ACCEPTED","PREPARING","READY"))
            tx.execute(t->kitchenOps.kitchenStatus(tenant,first,new KitchenStatusRequest(branch,status),kitchen));
        tx.execute(t->orders.updateStatus(tenant,first,new UpdateOrderStatusRequest(branch,"SERVED"),waiter));
        assertEquals("OPEN",tx.execute(t->checkout.detail(tenant,branch,visit,cashier)).bill().status());
        assertEquals("AWAITING_PAYMENT",jdbc.queryForObject("SELECT status FROM restaurant_orders WHERE id=?",String.class,second));

        tx.execute(t->checkout.confirmRound(tenant,visit,second,new Confirm(branch,UUID.randomUUID(),ROUND_TWO,"CASH",null),cashier));
        for(String status:java.util.List.of("ACCEPTED","PREPARING","READY"))
            tx.execute(t->kitchenOps.kitchenStatus(tenant,second,new KitchenStatusRequest(branch,status),kitchen));
        tx.execute(t->orders.updateStatus(tenant,second,new UpdateOrderStatusRequest(branch,"SERVED"),waiter));
        assertEquals("OPEN",tx.execute(t->checkout.detail(tenant,branch,visit,cashier)).bill().status());
        assertEquals("PAID",tx.execute(t->checkout.finishPaidVisit(tenant,branch,visit,cashier)).bill().status());
    }

    private void billingReady(CheckoutServiceImpl billing,UsernamePasswordAuthenticationToken cashier) {
        tx.execute(s->billing.change(tenant,branch,visit,true,cashier));
        tx.execute(s->billing.confirm(tenant,visit,new Confirm(branch,UUID.randomUUID(),ROUND_ONE,"CASH",null),cashier));
    }

    private void seed() {
        UUID category=UUID.randomUUID();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Fixture',?,?)",tenant,tenant.toString(),tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Main','A'),(?,?,'Other','B')",
                branch,tenant,otherBranch,tenant);
        jdbc.update("""
                INSERT INTO restaurant_tables(id,tenant_id,branch_id,table_number,display_name,qr_token)
                VALUES(?,?,?,'1','Table one',?),(?,?,?,'2','Other table',?)
                """,table,tenant,branch,qr,otherTable,tenant,otherBranch,otherQr);
        jdbc.update("INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number) VALUES(?,?,?,?,?)",
                visit,tenant,branch,table,visit.toString());
        jdbc.update("INSERT INTO menu_categories(id,tenant_id,name) VALUES(?,?,'Menu')",category,tenant);
        jdbc.update("INSERT INTO menu_items(id,tenant_id,category_id,name,base_price) VALUES(?,?,?,'Fixture dish',70)",menu,tenant,category);
    }

    private String session(UUID visitId, boolean verified, boolean expired) throws Exception {
        String token=UUID.randomUUID().toString().replace("-","").repeat(2);
        jdbc.update("""
                INSERT INTO dining_sessions(id,visit_id,token_hash,verified,expires_at) VALUES(gen_random_uuid(),?,?,?,?)
                """,visitId,hash(token),verified,java.sql.Timestamp.from(Instant.now().plusSeconds(expired?-60:3600)));
        return token;
    }

    private UUID round(String number, BigDecimal amount, String item, String token) throws Exception {
        UUID order=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO restaurant_orders(id,tenant_id,branch_id,table_id,table_visit_id,order_number,status,total_amount,dining_session_id)
                VALUES(?,?,?,?,?,?,'SERVED',?,(SELECT id FROM dining_sessions WHERE token_hash=?))
                """,order,tenant,branch,table,visit,number,amount,hash(token));
        jdbc.update("""
                INSERT INTO restaurant_order_items(tenant_id,order_id,menu_item_id,item_name,quantity,unit_price,line_total)
                VALUES(?,?,?,?,1,?,?)
                """,tenant,order,menu,item,amount,amount);
        return order;
    }

    private UsernamePasswordAuthenticationToken staff(String role,UUID scope) {
        UUID id=UUID.randomUUID(),membership=UUID.randomUUID(),roleId=UUID.randomUUID();
        jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,?,?,'fixture')",id,role,id+"@example.invalid");
        jdbc.update("INSERT INTO tenant_users(id,tenant_id,user_id) VALUES(?,?,?)",membership,tenant,id);
        if(scope!=null)jdbc.update("INSERT INTO branch_users(tenant_id,branch_id,tenant_user_id) VALUES(?,?,?)",tenant,scope,membership);
        jdbc.update("INSERT INTO roles(id,tenant_id,role_key,display_name) VALUES(?,?,?,?)",roleId,tenant,role,role);
        jdbc.update("""
                INSERT INTO role_permissions(role_id,permission_id) SELECT ?,id FROM permissions
                WHERE permission_key='payments:read' OR (? AND permission_key IN ('orders:read','kitchen:operate'))
                   OR (? AND permission_key IN ('orders:read','orders:manage','floor:read','floor:manage'))
                """,roleId,"KITCHEN".equals(role),"WAITER".equals(role));
        jdbc.update("INSERT INTO user_roles(tenant_id,tenant_user_id,role_id,branch_id) VALUES(?,?,?,?)",tenant,membership,roleId,scope);
        return new UsernamePasswordAuthenticationToken(id,null);
    }

    private static String receiptToken(String url) {
        return url.substring(url.lastIndexOf('/')+1,url.length()-4);
    }

    private static String hash(String token) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    }
}
