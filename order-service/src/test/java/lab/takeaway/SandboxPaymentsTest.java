package lab.takeaway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

/** Offline provider fixtures. These do not claim a real Alipay sandbox transaction. */
@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:payment-acceptance;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "takeaway.jobs.enabled=false",
      "takeaway.payment.mode=alipay-sandbox"
    })
@AutoConfigureMockMvc
class SandboxPaymentsTest {
  @Autowired SandboxPayments payments;
  @Autowired CommerceData d;
  @Autowired ManagementService management;
  @MockBean SandboxGateway gateway;
  @Autowired MockMvc http;
  final AccountUser alice = new AccountUser("alice", "", 0, "CUSTOMER", true);
  final AccountUser bob = new AccountUser("bob", "", 0, "CUSTOMER", true);
  final AccountUser north = new AccountUser("north", "", 1, "MANAGER", true);
  final OrderService.Actor actor = new OrderService.Actor("north", 1, true);

  @BeforeEach
  void provider() {
    when(gateway.configured()).thenReturn(true);
    when(gateway.precreate(anyString(), anyLong()))
        .thenReturn("https://sandbox.example.invalid/explicit-offline-qr-fixture");
  }

  String order() {
    var order =
        d.orders.create(
            actor, List.of(new OrderService.Item("N01", 1)), UUID.randomUUID().toString());
    String oid = (String) order.get("order_id");
    d.db.update("INSERT INTO commerce_orders VALUES(?,?,?,?,?,NULL)", oid, "alice", "{}", "", 0);
    return oid;
  }

  long amount(String oid) {
    return d.db.queryForObject("SELECT total_cents FROM orders WHERE id=?", Long.class, oid);
  }

  int stock() {
    return d.db.queryForObject("SELECT stock FROM menu WHERE sku='N01'", Integer.class);
  }

  void paid(String oid) {
    payments.start(alice, oid);
    when(gateway.query(oid))
        .thenReturn(
            new SandboxGateway.Trade(oid, "sandbox-trade-" + oid, amount(oid), "TRADE_SUCCESS"));
    payments.query(alice, oid);
  }

  @Test
  void onlyProviderConfirmationPaysAndRepeatedQueryIsIdempotent() {
    String oid = order();
    payments.start(alice, oid);
    when(gateway.query(oid))
        .thenReturn(
            new SandboxGateway.Trade(oid, "sandbox-trade-" + oid, amount(oid), "WAIT_BUYER_PAY"));
    assertEquals(false, payments.query(alice, oid).get("paid"));
    assertEquals("UNPAID", d.orders.order(actor, oid, false).get("STATUS"));
    paid(oid);
    assertEquals(true, payments.query(alice, oid).get("replayed"));
    assertEquals(
        1,
        d.db.queryForObject("SELECT COUNT(*) FROM payments WHERE order_id=?", Integer.class, oid));
  }

  @Test
  void amountMismatchAndOtherCustomerCannotConfirmPayment() {
    String oid = order();
    payments.start(alice, oid);
    when(gateway.query(oid))
        .thenReturn(
            new SandboxGateway.Trade(
                oid, "sandbox-trade-" + oid, amount(oid) + 1, "TRADE_SUCCESS"));
    assertThrows(OrderService.Problem.class, () -> payments.query(alice, oid));
    assertThrows(OrderService.Problem.class, () -> payments.query(bob, oid));
    assertEquals("UNPAID", d.orders.order(actor, oid, false).get("STATUS"));
  }

  @Test
  void precreateTimeoutKeepsOriginalOrderAndRetryIdentity() {
    String oid = order();
    when(gateway.precreate(eq(oid), anyLong()))
        .thenThrow(new OrderService.Problem("sandbox_request_unknown", 504))
        .thenReturn("https://sandbox.example.invalid/retried-same-order");
    assertThrows(OrderService.Problem.class, () -> payments.start(alice, oid));
    assertEquals(
        "UNKNOWN", d.one("SELECT state FROM sandbox_payments WHERE order_id=?", oid).get("state"));
    payments.start(alice, oid);
    verify(gateway, times(2)).precreate(oid, amount(oid));
    assertEquals(
        1,
        d.db.queryForObject(
            "SELECT COUNT(*) FROM sandbox_payments WHERE order_id=?", Integer.class, oid));
  }

  @Test
  void unknownRefundWaitsForQueryAndRestocksOnlyAfterConfirmationOnce() {
    String oid = order();
    paid(oid);
    int before = stock();
    int version = ((Number) d.orders.order(actor, oid, false).get("VERSION")).intValue();
    when(gateway.refund(eq(oid), anyString(), anyLong(), anyString()))
        .thenThrow(new OrderService.Problem("sandbox_refund_unknown", 504));
    assertThrows(
        OrderService.Problem.class, () -> payments.refund(north, oid, version, "商家拒单", false));
    assertEquals(before, stock());
    assertEquals("REFUND_PENDING", d.orders.order(actor, oid, false).get("STATUS"));
    String request =
        (String)
            d.one("SELECT request_id FROM sandbox_refunds WHERE order_id=?", oid).get("request_id");
    when(gateway.queryRefund(oid, request))
        .thenReturn(new SandboxGateway.Refund(oid, request, amount(oid), true));
    payments.refund(north, oid, version, "商家拒单", true);
    payments.refund(north, oid, version, "商家拒单", true);
    assertEquals(before + 1, stock());
    assertEquals(
        1,
        d.db.queryForObject("SELECT COUNT(*) FROM refunds WHERE order_id=?", Integer.class, oid));
    verify(gateway, times(1)).queryRefund(oid, request);
  }

  @Test
  void simulatedEndpointsCannotBypassSandboxConfirmation() {
    String oid = order();
    payments.start(alice, oid);
    assertThrows(
        OrderService.Problem.class,
        () -> d.orders.pay(actor, oid, "forged-payment-event", amount(oid)));
    paid(oid);
    assertThrows(OrderService.Problem.class, () -> management.reject(north, oid, 2, "绕过平台退款"));
    assertEquals("PAID", d.orders.order(actor, oid, false).get("STATUS"));
  }

  @Test
  void missingCredentialsNeverInventAProviderSuccess() {
    String oid = order();
    when(gateway.configured()).thenReturn(false);
    assertEquals(
        "alipay_sandbox_not_configured",
        assertThrows(OrderService.Problem.class, () -> payments.start(alice, oid)).code);
    verify(gateway, never()).precreate(anyString(), anyLong());
  }

  @Test
  void lateProviderSuccessRequiresReviewInsteadOfReopeningClosedOrder() {
    String oid = order();
    payments.start(alice, oid);
    d.orders.cancel(actor, oid, 1, "测试取消");
    when(gateway.query(oid))
        .thenReturn(
            new SandboxGateway.Trade(oid, "sandbox-trade-" + oid, amount(oid), "TRADE_SUCCESS"));
    assertEquals("REVIEW_REQUIRED", payments.query(alice, oid).get("state"));
    assertEquals("CANCELLED", d.orders.order(actor, oid, false).get("STATUS"));
    assertEquals(
        0,
        d.db.queryForObject("SELECT COUNT(*) FROM payments WHERE order_id=?", Integer.class, oid));
  }

  @Test
  void browserCannotForgeSuccessAndQrIsLimitedToItsOrderOwner() throws Exception {
    String oid = order();
    payments.start(alice, oid);
    when(gateway.query(oid))
        .thenReturn(
            new SandboxGateway.Trade(oid, "sandbox-trade-" + oid, amount(oid), "WAIT_BUYER_PAY"));
    http.perform(
            post("/api/customer/orders/" + oid + "/sandbox-payment/query")
                .with(httpBasic("alice", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1")
                .contentType("application/json")
                .content("{\"paid\":true}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paid").value(false));
    http.perform(
            get("/api/customer/orders/" + oid + "/sandbox-payment/qr")
                .with(httpBasic("bob", "TakeawayDemo!2026")))
        .andExpect(status().isNotFound());
    http.perform(
            get("/api/customer/orders/" + oid + "/sandbox-payment/qr")
                .with(httpBasic("alice", "TakeawayDemo!2026")))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith("image/svg+xml"));
    assertEquals("UNPAID", d.orders.order(actor, oid, false).get("STATUS"));
  }

  @Test
  void pagePaymentSignsItsOwnProductWithoutPrecreatingAQRTrade() throws Exception {
    String oid = order();
    when(gateway.pageUrl(oid, amount(oid)))
        .thenReturn(AlipaySandboxGateway.GATEWAY + "?signed=offline-fixture");
    http.perform(
            post("/api/customer/orders/" + oid + "/sandbox-payment/page")
                .with(httpBasic("alice", "TakeawayDemo!2026"))
                .header("X-Takeaway-Local", "1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.sandbox_page_url").exists());
    verify(gateway, never()).precreate(anyString(), anyLong());
    assertEquals("UNPAID", d.orders.order(actor, oid, false).get("STATUS"));
  }

  @Test
  void platformWithoutTradeRecordRemainsUnpaidWithoutInventingAnAmount() {
    String oid = order();
    payments.reserve(alice, oid);
    when(gateway.query(oid)).thenReturn(new SandboxGateway.Trade(oid, null, 0, "NOT_CREATED"));
    var result = payments.query(alice, oid);
    assertEquals(false, result.get("paid"));
    assertEquals("NOT_CREATED", result.get("state"));
    assertEquals("UNPAID", d.orders.order(actor, oid, false).get("STATUS"));
    assertEquals(
        0,
        d.db.queryForObject("SELECT COUNT(*) FROM payments WHERE order_id=?", Integer.class, oid));
  }
}
