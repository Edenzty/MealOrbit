package lab.takeaway;

import static lab.takeaway.CommerceData.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:commerce-test-v3;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
      "takeaway.jobs.enabled=false"
    })
@AutoConfigureMockMvc
class CommerceTest {
  @Autowired JdbcTemplate db;
  @Autowired CommerceData d;
  @Autowired CatalogService catalog;
  @Autowired CustomerService customers;
  @Autowired ManagementService management;
  @Autowired OrderService orders;
  @Autowired ReportService reports;
  @Autowired MockMvc http;
  @Autowired ObjectMapper json;
  final AccountUser alice = new AccountUser("alice", "", 0, "CUSTOMER", true),
      bob = new AccountUser("bob", "", 0, "CUSTOMER", true),
      north = new AccountUser("north", "", 1, "MANAGER", true),
      south = new AccountUser("south", "", 2, "MANAGER", true);

  @BeforeEach
  void reset() {
    for (String table :
        List.of(
            "consumer_receipts",
            "outbox",
            "order_events",
            "refunds",
            "stock_ledger",
            "admin_audit",
            "payments",
            "cancellations",
            "receipts",
            "commerce_order_lines",
            "commerce_orders",
            "order_items",
            "orders",
            "cart_lines",
            "cart_heads",
            "addresses",
            "accounts",
            "bundle_items",
            "bundles",
            "menu",
            "categories",
            "shops")) db.update("DELETE FROM " + table);
    orders.seed();
    catalog.seed();
    // Never reuse versioned cache keys between isolated fixtures.
    db.update("UPDATE shops SET catalog_version=?", System.nanoTime());
  }

  int num(Object o) {
    return integer(o);
  }

  String id(Map<String, Object> m) {
    return text(m.get("order_id"));
  }

  void problem(String code, Runnable action) {
    assertEquals(code, assertThrows(OrderService.Problem.class, action::run).code);
  }

  Map<String, Object> add(AccountUser user, String kind, String ref, int qty) {
    var cart = customers.cart(user, 1);
    return customers.setCart(user, 1, kind, ref, qty, num(cart.get("version")));
  }

  Map<String, Object> checkout(AccountUser u, String key) {
    var c = customers.cart(u, 1);
    var a = customers.addresses(u).get(0);
    return customers.checkout(
        u,
        1,
        text(a.get("id")),
        num(a.get("version")),
        num(c.get("version")),
        number(c.get("total_cents")),
        "少辣",
        key);
  }

  String simpleOrder(AccountUser u, String key) {
    add(u, "DISH", "N01", 1);
    return id(checkout(u, key));
  }

  int stock(String sku) {
    return db.queryForObject("SELECT stock FROM menu WHERE sku=?", Integer.class, sku);
  }

  Map<String, Object> getJson(String url, String user) throws Exception {
    var res =
        http.perform(get(url).with(httpBasic(user, "TakeawayDemo!2026")))
            .andExpect(status().isOk())
            .andReturn();
    return json.readValue(res.getResponse().getContentAsByteArray(), Map.class);
  }

  @Test
  void bundleCheckoutPaymentAndDeliveryCloseTheLoop() throws Exception {
    add(alice, "BUNDLE", "B01", 1);
    add(alice, "DISH", "N01", 1);
    var created = checkout(alice, "bundle-checkout");
    String oid = id(created);
    assertEquals(6200L, number(created.get("total_cents")));
    assertEquals(18, stock("N01"));
    assertEquals(29, stock("N03"));
    assertEquals(0, ((List<?>) customers.cart(alice, 1).get("items")).size());
    assertEquals(2, ((List<?>) customers.order(alice, oid).get("items")).size());
    customers.pay(alice, oid, "bundle-pay-001");
    orders.advance(new OrderService.Actor("north", 1, true), oid, 2, "PREPARING");
    orders.advance(new OrderService.Actor("north", 1, true), oid, 3, "DELIVERING");
    customers.receive(alice, oid, 4);
    assertEquals("COMPLETED", customers.order(alice, oid).get("status"));
    assertEquals(0L, number(management.reconcile(north).get("mismatches")));
    assertEquals("alice", getJson("/api/merchant/orders/" + oid, "north").get("customer"));
  }

  @Test
  void committedCheckoutTimeoutReplaysOriginalPayload() throws Exception {
    var cart = add(alice, "DISH", "N01", 1);
    Map<String, Object> payload =
        Map.of(
            "shopId",
            1,
            "addressId",
            "ADDR-ALICE",
            "addressVersion",
            1,
            "cartVersion",
            cart.get("version"),
            "expectedTotalCents",
            3000,
            "remark",
            "",
            "requestKey",
            "lost-checkout-001",
            "simulateTimeout",
            true);
    var builder =
        post("/api/customer/checkout")
            .with(httpBasic("alice", "TakeawayDemo!2026"))
            .header("X-Takeaway-Local", "1")
            .contentType("application/json")
            .content(json.writeValueAsBytes(payload));
    http.perform(builder).andExpect(status().isGatewayTimeout());
    var result =
        http.perform(
                post("/api/customer/checkout")
                    .with(httpBasic("alice", "TakeawayDemo!2026"))
                    .header("X-Takeaway-Local", "1")
                    .contentType("application/json")
                    .content(json.writeValueAsBytes(payload)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.replayed").value(true))
            .andReturn();
    assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    assertEquals(19, stock("N01"));
    assertNotNull(json.readTree(result.getResponse().getContentAsByteArray()).get("order_id"));
  }

  @Test
  void parallelCheckoutSameCartMakesOneOrder() throws Exception {
    add(alice, "DISH", "N01", 1);
    var c = customers.cart(alice, 1);
    int v = num(c.get("version"));
    var pool = Executors.newFixedThreadPool(4);
    try {
      var tasks = new ArrayList<Callable<String>>();
      for (int i = 0; i < 8; i++)
        tasks.add(
            () ->
                id(customers.checkout(alice, 1, "ADDR-ALICE", 1, v, 3000, "", "parallel-cart-1")));
      var ids = new HashSet<String>();
      for (var f : pool.invokeAll(tasks)) ids.add(f.get());
      assertEquals(1, ids.size());
      assertEquals(19, stock("N01"));
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void twoCustomersCompetingForLastStockDoNotOversell() throws Exception {
    db.update("UPDATE menu SET stock=1 WHERE sku='N01'");
    add(alice, "DISH", "N01", 1);
    add(bob, "DISH", "N01", 1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      List<Callable<String>> tasks = List.of(() -> attempt(alice), () -> attempt(bob));
      var results = new ArrayList<String>();
      for (var f : pool.invokeAll(tasks)) results.add(f.get());
      assertEquals(1, Collections.frequency(results, "ok"));
      assertEquals(1, Collections.frequency(results, "insufficient_stock"));
      assertEquals(0, stock("N01"));
    } finally {
      pool.shutdownNow();
    }
  }

  String attempt(AccountUser u) {
    try {
      checkout(u, "last-stock-" + u.username());
      return "ok";
    } catch (OrderService.Problem e) {
      return e.code;
    }
  }

  @Test
  void staleCartPriceClosedShopAndUnavailableItemsCannotCommit() {
    var c = add(alice, "DISH", "N01", 1);
    management.saveDish(north, "N01", false, "番茄牛肉饭", "N-RICE", 2900, "", true, 0, 1);
    problem(
        "price_changed_review_cart",
        () ->
            customers.checkout(
                alice, 1, "ADDR-ALICE", 1, num(c.get("version")), 3000, "", "stale-price-001"));
    management.setShop(north, 1, false, "休息", 200, 1000);
    problem("shop_closed", () -> checkout(alice, "closed-shop-001"));
    management.setShop(north, 2, true, "营业", 200, 1000);
    management.saveCategory(north, "N-RICE", "招牌饭食", 1, false, 1);
    problem("item_not_on_sale", () -> checkout(alice, "disabled-category"));
    var unavailable =
        ((List<Map<String, Object>>) catalog.view(1).get("bundles"))
            .stream().filter(b -> b.get("id").equals("B01")).findFirst().orElseThrow();
    assertEquals(false, unavailable.get("available"));
    assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    assertEquals(20, stock("N01"));
  }

  @Test
  void minimumAndBundleComponentsAreChecked() {
    add(alice, "DISH", "N03", 1);
    problem("below_minimum_order", () -> checkout(alice, "below-minimum-001"));
    var c = customers.cart(alice, 1);
    customers.clearCart(alice, 1, num(c.get("version")));
    add(alice, "BUNDLE", "B01", 1);
    management.saveDish(north, "N03", false, "柠檬红茶", "N-SNACK", 600, "", false, 0, 1);
    problem("item_not_on_sale", () -> checkout(alice, "off-bundle-001"));
    assertEquals(20, stock("N01"));
  }

  @Test
  void roleAndOwnershipChecksAreAppliedAtTheApi() throws Exception {
    String oid = simpleOrder(alice, "ownership-order");
    http.perform(get("/api/customer/orders/" + oid).with(httpBasic("bob", "TakeawayDemo!2026")))
        .andExpect(status().isNotFound());
    http.perform(get("/api/merchant/orders/" + oid).with(httpBasic("south", "TakeawayDemo!2026")))
        .andExpect(status().isNotFound());
    http.perform(get("/api/customer/cart?shopId=1").with(httpBasic("north", "TakeawayDemo!2026")))
        .andExpect(status().isForbidden());
    http.perform(
            post("/api/merchant/categories")
                .with(httpBasic("viewer", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1")
                .contentType("application/json")
                .content("{\"name\":\"forged\",\"sort\":1,\"enabled\":true}"))
        .andExpect(status().isForbidden());
    http.perform(
            post("/api/customer/cart")
                .with(httpBasic("alice", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1")
                .contentType("application/json")
                .content(
                    "{\"shopId\":1,\"kind\":\"DISH\",\"referenceId\":\"N01\",\"quantity\":1,\"expectedVersion\":3,\"customerId\":\"bob\"}"))
        .andExpect(status().isBadRequest());
    problem(
        "resource_not_found",
        () -> customers.checkout(bob, 1, "ADDR-ALICE", 1, 1, 3000, "", "foreign-address"));
    http.perform(
            post("/api/customer/cart")
                .with(httpBasic("alice", "TakeawayDemo!2026"))
                .contentType("application/json")
                .content("{}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void addressVersionAndHistoricalSnapshotAreIndependent() {
    String oid = simpleOrder(alice, "address-snapshot");
    customers.saveAddress(alice, "ADDR-ALICE", "新收件人", "13800000001", "另一区", "另一条路", true, 1);
    var order = customers.order(alice, oid);
    assertEquals("示例收件人", ((Map<?, ?>) order.get("address")).get("contact_name"));
    problem(
        "resource_version_changed",
        () -> customers.saveAddress(alice, "ADDR-ALICE", "失效修改", "13800000001", "区", "路", true, 1));
    problem("resource_not_found", () -> customers.deleteAddress(bob, "ADDR-ALICE", 2));
    var second = customers.saveAddress(alice, null, "备用", "13800000002", "区", "路", true, null);
    assertEquals(
        1,
        customers.addresses(alice).stream().filter(a -> num(a.get("default_flag")) == 1).count());
    customers.deleteAddress(alice, text(second.get("id")), 1);
    assertEquals(1, num(customers.addresses(alice).get(0).get("default_flag")));
  }

  @Test
  void remindersAreDeduplicatedAndRateLimited() {
    String oid = simpleOrder(alice, "reminder-order");
    problem("reminder_state_conflict", () -> customers.remind(alice, oid, "remind-before-pay"));
    customers.pay(alice, oid, "reminder-payment");
    var first = customers.remind(alice, oid, "same-reminder-key");
    var replay = customers.remind(alice, oid, "same-reminder-key");
    assertEquals(first.get("event_id"), replay.get("event_id"));
    assertEquals(true, replay.get("replayed"));
    problem("reminder_rate_limited", () -> customers.remind(alice, oid, "another-reminder-key"));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT COUNT(*) FROM order_events WHERE kind='CUSTOMER_REMINDER'", Integer.class));
  }

  @Test
  void rejectionRestocksAndRefundsExactlyOnce() {
    String oid = simpleOrder(alice, "reject-order-1");
    customers.pay(alice, oid, "reject-payment-1");
    assertEquals(false, management.reject(north, oid, 2, "售罄").get("replayed"));
    assertEquals(true, management.reject(north, oid, 2, "重试").get("replayed"));
    assertEquals(20, stock("N01"));
    assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM refunds", Integer.class));
    var report =
        reports.report(north, LocalDate.now(ZoneOffset.UTC), LocalDate.now(ZoneOffset.UTC));
    var totals = (Map<String, Object>) report.get("totals");
    assertEquals(3000L, number(totals.get("gross_cents")));
    assertEquals(3000L, number(totals.get("refund_cents")));
    assertEquals(0L, number(totals.get("net_cents")));
    assertEquals(0L, number(management.reconcile(north).get("mismatches")));
  }

  @Test
  void stockAdjustmentVersionsReplayAndReconcile() {
    var one = management.adjustStock(north, "N01", 5, 1, "补货", "restock-key-001");
    var two = management.adjustStock(north, "N01", 5, 1, "补货", "restock-key-001");
    assertEquals(25, num(one.get("stock")));
    assertEquals(true, two.get("replayed"));
    assertEquals(25, stock("N01"));
    problem(
        "idempotency_body_conflict",
        () -> management.adjustStock(north, "N01", 6, 1, "补货", "restock-key-001"));
    problem(
        "stock_below_zero",
        () -> management.adjustStock(north, "N01", -30, 2, "报损", "waste-key-001"));
    assertEquals(0L, number(management.reconcile(north).get("mismatches")));
  }

  @Test
  void employeeDisableIsEnforcedAndPasswordsAreNotReturned() throws Exception {
    management.addEmployee(north, "newstaff", "新店员", "Temporary!2026", "STAFF");
    http.perform(get("/api/merchant/me").with(httpBasic("newstaff", "Temporary!2026")))
        .andExpect(status().isOk());
    management.setEmployee(north, "newstaff", false, 1);
    http.perform(get("/api/merchant/me").with(httpBasic("newstaff", "Temporary!2026")))
        .andExpect(status().isUnauthorized());
    problem("cannot_modify_manager", () -> management.setEmployee(north, "north", false, 1));
    assertTrue(
        management.employees(north).stream().noneMatch(row -> row.containsKey("password_hash")));
    http.perform(get("/api/merchant/employees").with(httpBasic("staff", "TakeawayDemo!2026")))
        .andExpect(status().isForbidden());
  }

  @Test
  void reportExcelIsReadableAndTotalsMatch() throws Exception {
    String oid = simpleOrder(alice, "excel-order-001");
    customers.pay(alice, oid, "excel-payment-001");
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    byte[] bytes = reports.excel(north, today, today);
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
      var sheet = book.getSheetAt(0);
      assertEquals(today.toString(), sheet.getRow(1).getCell(0).getStringCellValue());
      assertEquals(30.0, sheet.getRow(1).getCell(5).getNumericCellValue());
      assertEquals("SUM(F2:F2)", sheet.getRow(2).getCell(5).getCellFormula());
      assertEquals(30.0, sheet.getRow(2).getCell(5).getNumericCellValue());
    }
    problem(
        "report_range_must_be_1_to_31_days",
        () -> reports.report(north, today.minusDays(31), today));
  }

  @Test
  void reorderUsesCurrentPriceAndCartVersion() {
    String oid = simpleOrder(alice, "reorder-first-1");
    var c = customers.cart(alice, 1);
    management.saveDish(north, "N01", false, "改版牛肉饭", "N-RICE", 3100, "", true, 0, 1);
    var cart = customers.reorder(alice, oid, num(c.get("version")));
    assertEquals(3300L, number(cart.get("total_cents")));
    problem("resource_version_changed", () -> customers.reorder(alice, oid, num(c.get("version"))));
  }

  @Test
  void scheduledJobsExpireAndCompleteWithoutSleeping() {
    String unpaid = simpleOrder(alice, "job-unpaid-001");
    String paid = simpleOrder(bob, "job-delivery-001");
    customers.pay(bob, paid, "job-paid-event");
    var actor = new OrderService.Actor("north", 1, true);
    orders.advance(actor, paid, 2, "PREPARING");
    orders.advance(actor, paid, 3, "DELIVERING");
    db.update("UPDATE orders SET expires_at=? WHERE id=?", orders.now().minusMinutes(1), unpaid);
    db.update("UPDATE orders SET updated_at=? WHERE id=?", orders.now().minusHours(3), paid);
    var jobs = new OrderJobs(d, catalog);
    jobs.tick();
    jobs.tick();
    assertEquals("CANCELLED", customers.order(alice, unpaid).get("status"));
    assertEquals("COMPLETED", customers.order(bob, paid).get("status"));
    assertEquals(1L, number(jobs.status().get("expired")));
    assertEquals(1L, number(jobs.status().get("auto_completed")));
    assertEquals("", jobs.status().get("last_error"));
    assertEquals(0L, number(management.reconcile(north).get("mismatches")));
  }
}
