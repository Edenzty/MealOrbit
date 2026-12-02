package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class SandboxPayments {
  final CommerceData d;
  final SandboxGateway gateway;
  final String mode;

  public SandboxPayments(
      CommerceData d,
      SandboxGateway gateway,
      @Value("${takeaway.payment.mode:simulation_only}") String mode) {
    this.d = d;
    this.gateway = gateway;
    this.mode = mode;
  }

  void requireEnabled() {
    if (!mode.equals("alipay-sandbox"))
      throw new OrderService.Problem("alipay_sandbox_not_enabled", 503);
    if (!gateway.configured()) throw new OrderService.Problem("alipay_sandbox_not_configured", 503);
  }

  Map<String, Object> owned(AccountUser user, String oid, boolean lock) {
    var order =
        d.one(
            "SELECT o.* FROM orders o JOIN commerce_orders c ON c.order_id=o.id WHERE o.id=? AND"
                + " c.customer_id=?"
                + (lock ? " FOR UPDATE" : ""),
            oid,
            user.username());
    return order;
  }

  OrderService.Actor actor(Map<String, Object> order) {
    return new OrderService.Actor("alipay-sandbox", number(order.get("shop_id")), true);
  }

  long reserve(AccountUser user, String oid) {
    requireEnabled();
    return d.tx.execute(
        status -> {
          var order = owned(user, oid, true);
          if (!order.get("status").equals("UNPAID"))
            throw new OrderService.Problem("payment_state_conflict", 409);
          if (d.orders
              .now()
              .isAfter(
                  java.time.LocalDateTime.parse(text(order.get("expires_at")).replace("Z", ""))))
            throw new OrderService.Problem("order_payment_expired", 409);
          long cents = number(order.get("total_cents"));
          if (d.rows("SELECT order_id FROM sandbox_payments WHERE order_id=?", oid).isEmpty())
            d.db.update(
                "INSERT INTO sandbox_payments VALUES(?,?,?,NULL,NULL,NULL,?)",
                oid,
                cents,
                "CREATING",
                d.orders.now());
          return cents;
        });
  }

  public Map<String, Object> start(AccountUser user, String oid) {
    long amount = reserve(user, oid);
    var existing = d.one("SELECT * FROM sandbox_payments WHERE order_id=?", oid);
    if (existing.get("qr_code") != null) return existing;
    try {
      String qr = gateway.precreate(oid, amount);
      d.db.update(
          "UPDATE sandbox_payments SET qr_code=?,state=CASE WHEN state IN ('CREATING','UNKNOWN')"
              + " THEN 'PENDING' ELSE state END,last_error=NULL,updated_at=? WHERE order_id=?",
          qr,
          d.orders.now(),
          oid);
    } catch (OrderService.Problem unknown) {
      d.db.update(
          "UPDATE sandbox_payments SET state='UNKNOWN',last_error=?,updated_at=? WHERE order_id=?"
              + " AND state IN ('CREATING','UNKNOWN')",
          unknown.code,
          d.orders.now(),
          oid);
      throw unknown;
    }
    return d.one("SELECT * FROM sandbox_payments WHERE order_id=?", oid);
  }

  public Map<String, Object> query(AccountUser user, String oid) {
    requireEnabled();
    owned(user, oid, false);
    var expected = d.one("SELECT * FROM sandbox_payments WHERE order_id=?", oid);
    var trade = gateway.query(oid); // Network I/O is outside the database transaction.
    if (oid.equals(trade.orderId()) && "NOT_CREATED".equals(trade.state()))
      return Map.of("order_id", oid, "state", "NOT_CREATED", "paid", false);
    if (!oid.equals(trade.orderId()) || trade.amountCents() != number(expected.get("amount_cents")))
      throw new OrderService.Problem("sandbox_payment_identity_or_amount_mismatch", 409);
    if (!Set.of("TRADE_SUCCESS", "TRADE_FINISHED").contains(trade.state()))
      return Map.of("order_id", oid, "state", trade.state(), "paid", false);
    if (trade.tradeNo() == null || !trade.tradeNo().matches("[a-zA-Z0-9_-]{8,100}"))
      throw new OrderService.Problem("sandbox_trade_id_invalid", 502);
    return d.tx.execute(
        status -> {
          var order = owned(user, oid, true);
          var local = d.one("SELECT * FROM sandbox_payments WHERE order_id=? FOR UPDATE", oid);
          if (local.get("state").equals("PAID")) {
            if (!trade.tradeNo().equals(local.get("trade_no")))
              throw new OrderService.Problem("sandbox_trade_conflict", 409);
            return Map.of("order_id", oid, "state", "PAID", "replayed", true);
          }
          if (!order.get("status").equals("UNPAID")
              || !d.orders
                  .now()
                  .isBefore(
                      java.time.LocalDateTime.parse(
                          text(order.get("expires_at")).replace("Z", "")))) {
            d.db.update(
                "UPDATE sandbox_payments SET"
                    + " state='REVIEW_REQUIRED',trade_no=?,last_error='late_payment_after_local_close',updated_at=?"
                    + " WHERE order_id=?",
                trade.tradeNo(),
                d.orders.now(),
                oid);
            return Map.of(
                "order_id",
                oid,
                "state",
                "REVIEW_REQUIRED",
                "reason",
                "provider_paid_but_local_order_closed_or_expired");
          }
          var response =
              d.orders.confirmSandboxPayment(
                  actor(order), oid, trade.tradeNo(), trade.amountCents());
          d.db.update(
              "UPDATE sandbox_payments SET state='PAID',trade_no=?,last_error=NULL,updated_at=?"
                  + " WHERE order_id=?",
              trade.tradeNo(),
              d.orders.now(),
              oid);
          return response;
        });
  }

  public Map<String, Object> refund(
      AccountUser user, String oid, int version, String reason, boolean queryOnly) {
    requireEnabled();
    if (!Set.of("MANAGER", "STAFF").contains(user.role()))
      throw new OrderService.Problem("order_operator_required", 403);
    String note = required(reason, 200);
    var request =
        d.tx.execute(
            status -> {
              var order =
                  d.orders.order(
                      new OrderService.Actor(user.username(), user.shopId(), true), oid, true);
              var payment = d.one("SELECT * FROM sandbox_payments WHERE order_id=?", oid);
              if (!payment.get("state").equals("PAID"))
                throw new OrderService.Problem("sandbox_payment_not_confirmed", 409);
              var old = d.rows("SELECT * FROM sandbox_refunds WHERE order_id=? FOR UPDATE", oid);
              if (!old.isEmpty()) return old.get(0);
              if (queryOnly) throw new OrderService.Problem("refund_request_not_found", 404);
              if (integer(order.get("VERSION")) != version || !order.get("STATUS").equals("PAID"))
                throw new OrderService.Problem("order_version_or_state_conflict", 409);
              d.db.update(
                  "UPDATE orders SET status='REFUND_PENDING',version=version+1,updated_at=? WHERE"
                      + " id=?",
                  d.orders.now(),
                  oid);
              d.db.update(
                  "INSERT INTO sandbox_refunds VALUES(?,?,?,?,?,?,?)",
                  oid,
                  "RF-" + oid,
                  order.get("TOTAL_CENTS"),
                  "PENDING",
                  note,
                  null,
                  d.orders.now());
              return d.one("SELECT * FROM sandbox_refunds WHERE order_id=?", oid);
            });
    if (request.get("state").equals("SUCCEEDED"))
      return Map.of("order_id", oid, "refund_state", "SUCCEEDED", "replayed", true);
    SandboxGateway.Refund response;
    try {
      response =
          queryOnly
              ? gateway.queryRefund(oid, text(request.get("request_id")))
              : gateway.refund(
                  oid,
                  text(request.get("request_id")),
                  number(request.get("amount_cents")),
                  text(request.get("reason")));
    } catch (OrderService.Problem unknown) {
      d.db.update(
          "UPDATE sandbox_refunds SET state='UNKNOWN',last_error=?,updated_at=? WHERE order_id=?"
              + " AND state<>'SUCCEEDED'",
          unknown.code,
          d.orders.now(),
          oid);
      throw unknown;
    }
    if (!oid.equals(response.orderId())
        || !request.get("request_id").equals(response.requestId())
        || response.amountCents() != number(request.get("amount_cents")))
      throw new OrderService.Problem("sandbox_refund_identity_or_amount_mismatch", 409);
    if (!response.completed()) return Map.of("order_id", oid, "refund_state", "PENDING");
    return d.tx.execute(
        status -> {
          var order =
              d.orders.order(
                  new OrderService.Actor(user.username(), user.shopId(), true), oid, true);
          var current = d.one("SELECT * FROM sandbox_refunds WHERE order_id=? FOR UPDATE", oid);
          if (current.get("state").equals("SUCCEEDED"))
            return Map.of("order_id", oid, "refund_state", "SUCCEEDED", "replayed", true);
          if (!order.get("STATUS").equals("REFUND_PENDING"))
            throw new OrderService.Problem("refund_order_state_conflict", 409);
          var actor = new OrderService.Actor(user.username(), user.shopId(), true);
          for (var item : d.rows("SELECT * FROM order_items WHERE order_id=? ORDER BY sku", oid)) {
            d.db.update(
                "UPDATE menu SET stock=stock+? WHERE sku=? AND shop_id=?",
                item.get("quantity"),
                item.get("sku"),
                user.shopId());
            d.orders.stockEntry(
                actor,
                text(item.get("sku")),
                oid,
                integer(item.get("quantity")),
                "SANDBOX_REFUNDED");
          }
          String eid =
              d.orders.event(
                  oid,
                  "REFUND_SANDBOX_CONFIRMED",
                  user.username(),
                  Map.of(
                      "request_id", response.requestId(), "amount_cents", response.amountCents()));
          d.db.update(
              "INSERT INTO refunds VALUES(?,?,?,?,?)",
              oid,
              eid,
              response.amountCents(),
              request.get("reason"),
              d.orders.now());
          d.db.update(
              "UPDATE orders SET status='REJECTED',version=version+1,updated_at=? WHERE id=?",
              d.orders.now(),
              oid);
          d.db.update(
              "UPDATE sandbox_refunds SET state='SUCCEEDED',last_error=NULL,updated_at=? WHERE"
                  + " order_id=?",
              d.orders.now(),
              oid);
          return Map.of("order_id", oid, "refund_state", "SUCCEEDED", "replayed", false);
        });
  }

  public Map<String, Object> info() {
    return Map.of(
        "mode",
        mode,
        "sandbox_configured",
        gateway.configured(),
        "gateway",
        AlipaySandboxGateway.GATEWAY,
        "confirmation",
        "signed_provider_query_only_no_browser_trust",
        "live_sandbox_acceptance",
        "requires_user_sandbox_credentials");
  }
}
