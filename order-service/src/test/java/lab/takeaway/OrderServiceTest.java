package lab.takeaway;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:orders-test-v3;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
      "takeaway.jobs.enabled=false"
    })
@AutoConfigureMockMvc
class OrderServiceTest {
  @Autowired OrderService service;
  @Autowired JdbcTemplate db;
  @Autowired MockMvc http;
  final OrderService.Actor north = new OrderService.Actor("north", 1, true),
      south = new OrderService.Actor("south", 2, true),
      viewer = new OrderService.Actor("viewer", 1, false);

  @BeforeEach
  void reset() {
    for (String table :
        List.of(
            "consumer_receipts",
            "outbox",
            "order_events",
            "payments",
            "cancellations",
            "receipts",
            "order_items",
            "orders")) db.update("DELETE FROM " + table);
    db.update("UPDATE menu SET stock=20");
  }

  Map<String, Object> checkout(String key) {
    return service.create(north, List.of(new OrderService.Item("N01", 1)), key);
  }

  String oid(Map<String, Object> response) {
    return (String) response.get("order_id");
  }

  int stock() {
    return db.queryForObject("SELECT stock FROM menu WHERE sku='N01'", Integer.class);
  }

  void problem(String expected, Runnable action) {
    assertEquals(expected, assertThrows(OrderService.Problem.class, action::run).code);
  }

  @Test
  void priceAndSameKeyReplay() {
    var first = checkout("checkout-001");
    var repeat = checkout("checkout-001");
    assertEquals(2800L, ((Number) first.get("total_cents")).longValue());
    assertEquals(first.get("order_id"), repeat.get("order_id"));
    assertEquals(true, repeat.get("replayed"));
    assertEquals(19, stock());
    problem(
        "idempotency_body_conflict",
        () -> service.create(north, List.of(new OrderService.Item("N01", 2)), "checkout-001"));
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 0, 21, 100})
  void badQuantityDoesNotWrite(int quantity) {
    problem(
        "invalid_items",
        () ->
            service.create(north, List.of(new OrderService.Item("N01", quantity)), "quantity-bad"));
    assertEquals(20, stock());
    assertTrue(service.orders(north).isEmpty());
  }

  @Test
  void duplicateSkuAndCrossShopRejected() {
    problem(
        "invalid_items",
        () ->
            service.create(
                north,
                List.of(new OrderService.Item("N01", 1), new OrderService.Item("N01", 1)),
                "duplicate-sku"));
    problem(
        "sku_not_in_shop",
        () ->
            service.create(
                north,
                List.of(new OrderService.Item("N01", 1), new OrderService.Item("S01", 1)),
                "cross-shop-sku"));
    assertEquals(20, stock());
    assertTrue(service.orders(north).isEmpty());
  }

  @Test
  void concurrentSameKeyHasOneOrder() throws Exception {
    var pool = Executors.newFixedThreadPool(6);
    try {
      var tasks = new ArrayList<Callable<Map<String, Object>>>();
      for (int i = 0; i < 12; i++) tasks.add(() -> checkout("concurrent-key"));
      var results = pool.invokeAll(tasks);
      var ids = new HashSet<Object>();
      int created = 0;
      for (var future : results) {
        var result = future.get();
        ids.add(result.get("order_id"));
        if (Boolean.FALSE.equals(result.get("replayed"))) created++;
      }
      assertEquals(1, ids.size());
      assertEquals(1, created);
      assertEquals(19, stock());
      assertEquals(1, service.orders(north).size());
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void lastStockCannotBeOversold() throws Exception {
    db.update("UPDATE menu SET stock=1 WHERE sku='N01'");
    var pool = Executors.newFixedThreadPool(2);
    try {
      List<Callable<String>> tasks =
          List.of(() -> attemptCheckout("last-stock-a"), () -> attemptCheckout("last-stock-b"));
      var results = pool.invokeAll(tasks);
      var values = new ArrayList<String>();
      for (var f : results) values.add(f.get());
      assertEquals(1, Collections.frequency(values, "ok"));
      assertEquals(1, Collections.frequency(values, "insufficient_stock"));
      assertEquals(0, stock());
    } finally {
      pool.shutdownNow();
    }
  }

  String attemptCheckout(String key) {
    try {
      checkout(key);
      return "ok";
    } catch (OrderService.Problem e) {
      return e.code;
    }
  }

  @Test
  void outboxFailureRollsBackBusinessAndReceipt() {
    db.execute(
        "ALTER TABLE outbox ADD CONSTRAINT reject_created CHECK(payload NOT LIKE '%CREATED%')");
    try {
      assertThrows(RuntimeException.class, () -> checkout("outbox-failure"));
      assertEquals(20, stock());
      assertTrue(service.orders(north).isEmpty());
      assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM receipts", Integer.class));
    } finally {
      db.execute("ALTER TABLE outbox DROP CONSTRAINT reject_created");
    }
    assertEquals(false, checkout("outbox-failure").get("replayed"));
  }

  @Test
  void cancellationRestocksOnceEvenWithOldVersion() {
    String id = oid(checkout("cancel-order"));
    var a = service.cancel(north, id, 1, "customer changed mind");
    var b = service.cancel(north, id, 1, "retry after timeout");
    assertEquals(a.get("event_id"), b.get("event_id"));
    assertEquals(true, b.get("replayed"));
    assertEquals(20, stock());
    assertEquals(2, service.events(north, id).size());
  }

  @Test
  void concurrentCancellationsHaveOneBusinessEffect() throws Exception {
    String id = oid(checkout("cancel-race"));
    var pool = Executors.newFixedThreadPool(4);
    try {
      var tasks = new ArrayList<Callable<Map<String, Object>>>();
      for (int i = 0; i < 8; i++)
        tasks.add(() -> service.cancel(north, id, 1, "parallel cancellation"));
      var ids = new HashSet<Object>();
      for (var f : pool.invokeAll(tasks)) ids.add(f.get().get("event_id"));
      assertEquals(1, ids.size());
      assertEquals(20, stock());
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void paymentAmountAndEventAreVerified() {
    String id = oid(checkout("pay-order-1"));
    problem("payment_amount_mismatch", () -> service.pay(north, id, "payment-evt-1", 1));
    assertEquals(false, service.pay(north, id, "payment-evt-1", 2800).get("replayed"));
    assertEquals(true, service.pay(north, id, "payment-evt-1", 2800).get("replayed"));
    problem("payment_event_conflict", () -> service.pay(north, id, "payment-evt-1", 2801));
    problem("only_unpaid_cancellation", () -> service.cancel(north, id, 2, "should refuse paid"));
    assertEquals(19, stock());
    assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM payments", Integer.class));
  }

  @Test
  void staleAndIllegalTransitionsAreRejected() {
    String id = oid(checkout("state-order"));
    problem("invalid_transition", () -> service.advance(north, id, 1, "COMPLETED"));
    service.pay(north, id, "state-pay-001", 2800);
    problem("order_version_conflict", () -> service.advance(north, id, 1, "PREPARING"));
    problem("invalid_transition", () -> service.advance(north, id, 2, "COMPLETED"));
    service.advance(north, id, 2, "PREPARING");
    service.advance(north, id, 3, "DELIVERING");
    assertEquals("COMPLETED", service.advance(north, id, 4, "COMPLETED").get("STATUS"));
  }

  @Test
  void onePaymentEventCannotPayTwoOrdersConcurrently() throws Exception {
    String first = oid(checkout("pay-conflict-1")), second = oid(checkout("pay-conflict-2"));
    var pool = Executors.newFixedThreadPool(2);
    try {
      List<Callable<String>> work =
          List.of(() -> attemptPayment(first), () -> attemptPayment(second));
      var results = new ArrayList<String>();
      for (var f : pool.invokeAll(work)) results.add(f.get());
      assertEquals(1, Collections.frequency(results, "ok"));
      assertEquals(1, Collections.frequency(results, "payment_event_conflict"));
      assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM payments", Integer.class));
      assertEquals(
          1, db.queryForObject("SELECT COUNT(*) FROM orders WHERE status='PAID'", Integer.class));
    } finally {
      pool.shutdownNow();
    }
  }

  String attemptPayment(String id) {
    try {
      service.pay(north, id, "shared-payment-event", 2800);
      return "ok";
    } catch (OrderService.Problem e) {
      return e.code;
    }
  }

  @Test
  void timeoutScanAndPaymentRaceRespectState() {
    String id = oid(checkout("expiry-order"));
    db.update(
        "UPDATE orders SET expires_at=? WHERE id=?",
        java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1),
        id);
    problem("order_payment_expired", () -> service.pay(north, id, "expiry-pay-1", 2800));
    assertEquals(1, service.expire(north).get("cancelled"));
    assertEquals(0, service.expire(north).get("cancelled"));
    assertEquals(20, stock());
  }

  @Test
  void deliveredButAckLostIsSafeToRetry() {
    checkout("dispatch-order");
    problem("simulated_ack_lost_after_consumer_commit", () -> service.dispatch(north, true));
    assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM consumer_receipts", Integer.class));
    assertEquals(1L, service.stats(north).get("outbox_pending"));
    service.dispatch(north, false);
    service.dispatch(north, false);
    assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM consumer_receipts", Integer.class));
    assertEquals(0L, service.stats(north).get("outbox_pending"));
    assertEquals(2, ((Number) service.outbox(north).get(0).get("ATTEMPTS")).intValue());
  }

  @Test
  void shopsAndViewerCannotWrite() {
    String id = oid(checkout("scope-order"));
    problem("order_not_found", () -> service.order(south, id, false));
    problem(
        "manager_required",
        () -> service.create(viewer, List.of(new OrderService.Item("N01", 1)), "readonly-order"));
  }

  @Test
  void statisticsAndCsvAreConsistent() {
    String id = oid(checkout("stats-order"));
    service.pay(north, id, "stats-payment", 2800);
    assertEquals(2800L, service.stats(north).get("paid_cents"));
    assertTrue(service.csv(north).contains(id));
    assertFalse(service.csv(south).contains(id));
    assertTrue(OrderService.csvCell("=SUM(A1:A2)").startsWith("\"'="));
  }

  @Test
  void httpAuthAndSchemaBoundaries() throws Exception {
    http.perform(get("/index.html"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("商家工作台")));
    http.perform(get("/api/orders")).andExpect(status().isUnauthorized());
    http.perform(
            post("/api/orders")
                .with(httpBasic("north", "TakeawayDemo!2026"))
                .contentType("application/json")
                .content("{}"))
        .andExpect(status().isForbidden());
    http.perform(
            post("/api/orders")
                .with(httpBasic("north", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1")
                .contentType("application/json")
                .content(
                    "{\"items\":[{\"sku\":\"N01\",\"quantity\":1}],\"requestKey\":\"http-checkout\",\"price\":1}"))
        .andExpect(status().isBadRequest());
    http.perform(
            post("/api/orders")
                .with(httpBasic("viewer", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1")
                .contentType("application/json")
                .content(
                    "{\"items\":[{\"sku\":\"N01\",\"quantity\":1}],\"requestKey\":\"http-viewer\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void httpTimeoutAfterCommitReusesOrder() throws Exception {
    String body =
        "{\"items\":[{\"sku\":\"N01\",\"quantity\":1}],\"requestKey\":\"http-timeout\",\"simulateTimeout\":true}";
    http.perform(
            post("/api/orders")
                .with(httpBasic("north", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1")
                .contentType("application/json")
                .content(body))
        .andExpect(status().isGatewayTimeout());
    http.perform(
            post("/api/orders")
                .with(httpBasic("north", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1")
                .contentType("application/json")
                .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.replayed").value(true));
    assertEquals(19, stock());
  }
}
