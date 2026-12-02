package lab.takeaway;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {
  public record Actor(String name, long shop, boolean manager) {}

  public record Item(String sku, int quantity) {}

  public static class Problem extends RuntimeException {
    public final String code;
    public final int status;

    public Problem(String code, int status) {
      super(code);
      this.code = code;
      this.status = status;
    }
  }

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final ObjectMapper json;
  private final Clock clock;
  private final ObjectProvider<NoticeHub> notices;

  @org.springframework.beans.factory.annotation.Autowired
  private ObjectProvider<BrokerOutbox> broker;

  @org.springframework.beans.factory.annotation.Value("${takeaway.payment.mode:simulation_only}")
  private String paymentMode = "simulation_only";

  public OrderService(
      JdbcTemplate db,
      TransactionTemplate tx,
      ObjectMapper json,
      Clock clock,
      ObjectProvider<NoticeHub> notices) {
    this.db = db;
    this.tx = tx;
    this.json = json;
    this.clock = clock;
    this.notices = notices;
    seed();
  }

  public static Actor actor(Authentication auth) {
    if (auth.getPrincipal() instanceof AccountUser user) {
      if (user.role().equals("CUSTOMER")) throw new Problem("merchant_account_required", 403);
      return new Actor(
          user.username(), user.shopId(), Set.of("MANAGER", "STAFF").contains(user.role()));
    }
    String name = auth.getName();
    if (!Set.of("north", "south", "viewer").contains(name)) throw new Problem("unknown_actor", 403);
    return new Actor(
        name,
        name.equals("south") ? 2 : 1,
        auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_MANAGER")));
  }

  private void manager(Actor actor) {
    if (!actor.manager()) throw new Problem("manager_required", 403);
  }

  LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  static String id(String prefix) {
    return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
  }

  String encode(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  Map<String, Object> decode(String value) {
    try {
      return json.readValue(value, new TypeReference<Map<String, Object>>() {});
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  String hash(Object value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(
                      json.writer()
                          .with(
                              com.fasterxml.jackson.databind.SerializationFeature
                                  .ORDER_MAP_ENTRIES_BY_KEYS)
                          .writeValueAsBytes(value)));
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  void seed() {
    if (db.queryForObject("SELECT COUNT(*) FROM menu", Integer.class) == 0) {
      db.update(
          "INSERT INTO menu(sku,shop_id,name,price_cents,stock)"
              + " VALUES('N01',1,'番茄牛肉饭',2800,20),('N02',1,'菌菇鸡肉饭',2400,20),('S01',2,'南店招牌饭',2600,20)");
    }
  }

  private List<Map<String, Object>> rows(String sql, Object... args) {
    return db.queryForList(sql, args).stream()
        .map(
            row -> {
              Map<String, Object> upper = new LinkedHashMap<>();
              row.forEach((key, value) -> upper.put(key.toUpperCase(Locale.ROOT), value));
              return upper;
            })
        .toList();
  }

  public List<Map<String, Object>> menu(Actor a) {
    return rows("SELECT * FROM menu WHERE shop_id=? ORDER BY sku", a.shop());
  }

  public List<Map<String, Object>> orders(Actor a) {
    return rows("SELECT * FROM orders WHERE shop_id=? ORDER BY created_at DESC,id", a.shop());
  }

  public Map<String, Object> order(Actor a, String oid, boolean lock) {
    var rows =
        rows(
            "SELECT * FROM orders WHERE id=? AND shop_id=?" + (lock ? " FOR UPDATE" : ""),
            oid,
            a.shop());
    if (rows.isEmpty()) throw new Problem("order_not_found", 404);
    return rows.get(0);
  }

  Map<String, Object> receipt(Actor a, String op, String key, String body) {
    var rows =
        rows(
            "SELECT * FROM receipts WHERE actor=? AND operation=? AND request_key=?",
            a.name(),
            op,
            key);
    if (rows.isEmpty()) return null;
    if (!body.equals(rows.get(0).get("BODY_HASH")))
      throw new Problem("idempotency_body_conflict", 409);
    var response = decode((String) rows.get(0).get("RESPONSE"));
    response.put("replayed", true);
    return response;
  }

  void saveReceipt(Actor a, String op, String key, String body, Map<String, Object> result) {
    db.update("INSERT INTO receipts VALUES(?,?,?,?,?)", a.name(), op, key, body, encode(result));
  }

  public Map<String, Object> create(Actor a, List<Item> items, String key) {
    return createQuoted(a, items, key, null, "");
  }

  Map<String, Object> createQuoted(
      Actor a, List<Item> items, String key, Long quotedTotal, String quoteHash) {
    manager(a);
    if (key == null
        || key.length() < 8
        || key.length() > 100
        || items == null
        || items.isEmpty()
        || items.size() > (quotedTotal == null ? 10 : 50)) throw new Problem("invalid_order", 422);
    var seen = new HashSet<String>();
    for (var item : items)
      if (item == null
          || item.sku() == null
          || !seen.add(item.sku())
          || item.quantity() < 1
          || item.quantity() > (quotedTotal == null ? 20 : 200))
        throw new Problem("invalid_items", 422);
    var sorted = items.stream().sorted(Comparator.comparing(Item::sku)).toList();
    String body = hash(List.of(sorted, quotedTotal == null ? -1 : quotedTotal, quoteHash));
    try {
      return tx.execute(
          status -> {
            var old = receipt(a, "create", key, body);
            if (old != null) return old;
            long total = 0;
            var prices = new HashMap<String, Long>();
            for (var item : sorted) {
              var rows =
                  rows(
                      "SELECT * FROM menu WHERE sku=? AND shop_id=? FOR UPDATE",
                      item.sku(),
                      a.shop());
              if (rows.isEmpty()) throw new Problem("sku_not_in_shop", 404);
              var row = rows.get(0);
              long price = ((Number) row.get("PRICE_CENTS")).longValue();
              prices.put(item.sku(), price);
              total += price * item.quantity();
              if (!"ON".equals(row.get("SALE_STATUS"))) throw new Problem("dish_not_on_sale", 409);
              if (db.update(
                      "UPDATE menu SET stock=stock-? WHERE sku=? AND stock>=?",
                      item.quantity(),
                      item.sku(),
                      item.quantity())
                  != 1) throw new Problem("insufficient_stock", 409);
            }
            if (quotedTotal != null) {
              if (quotedTotal <= 0 || quotedTotal > 100000000)
                throw new Problem("invalid_quote", 422);
              total = quotedTotal;
            }
            String oid = id("ORD-");
            LocalDateTime created = now();
            db.update(
                "INSERT INTO"
                    + " orders(id,shop_id,actor,status,total_cents,version,created_at,expires_at,updated_at)"
                    + " VALUES(?,?,?,'UNPAID',?,1,?,?,?)",
                oid,
                a.shop(),
                a.name(),
                total,
                created,
                created.plusMinutes(15),
                created);
            for (var item : sorted) {
              db.update(
                  "INSERT INTO order_items VALUES(?,?,?,?)",
                  oid,
                  item.sku(),
                  item.quantity(),
                  prices.get(item.sku()));
              stockEntry(a, item.sku(), oid, -item.quantity(), "ORDER_RESERVED");
            }
            event(oid, "CREATED", a.name(), Map.of("mode", "synthetic_demo", "total_cents", total));
            var result = new LinkedHashMap<String, Object>();
            result.put("order_id", oid);
            result.put("total_cents", total);
            result.put("version", 1);
            result.put("replayed", false);
            saveReceipt(a, "create", key, body, result);
            return result;
          });
    } catch (DuplicateKeyException conflict) {
      var prior = receipt(a, "create", key, body);
      if (prior != null) return prior;
      throw conflict;
    }
  }

  public Map<String, Object> pay(Actor a, String oid, String eventId, long amount) {
    if (!paymentMode.equals("simulation_only")
        || db.queryForObject(
                "SELECT COUNT(*) FROM sandbox_payments WHERE order_id=?", Integer.class, oid)
            > 0) throw new Problem("simulated_payment_disabled_for_sandbox", 409);
    return settlePayment(a, oid, eventId, amount, "PAYMENT_SIMULATED");
  }

  Map<String, Object> confirmSandboxPayment(Actor a, String oid, String eventId, long amount) {
    return settlePayment(a, oid, eventId, amount, "PAYMENT_SANDBOX_CONFIRMED");
  }

  private Map<String, Object> settlePayment(
      Actor a, String oid, String eventId, long amount, String kind) {
    manager(a);
    if (eventId == null || eventId.length() < 8 || eventId.length() > 100 || amount <= 0)
      throw new Problem("invalid_payment", 422);
    String body = hash(List.of(oid, amount));
    try {
      return tx.execute(
          status -> {
            var o = order(a, oid, true);
            var previous = rows("SELECT * FROM payments WHERE event_id=?", eventId);
            if (!previous.isEmpty()) {
              if (!body.equals(previous.get(0).get("BODY_HASH")))
                throw new Problem("payment_event_conflict", 409);
              return Map.of("order_id", oid, "status", "PAID", "replayed", true);
            }
            if (((Number) o.get("TOTAL_CENTS")).longValue() != amount)
              throw new Problem("payment_amount_mismatch", 409);
            if (!o.get("STATUS").equals("UNPAID")) throw new Problem("payment_state_conflict", 409);
            if (!((java.sql.Timestamp) o.get("EXPIRES_AT")).toLocalDateTime().isAfter(now()))
              throw new Problem("order_payment_expired", 409);
            db.update("INSERT INTO payments VALUES(?,?,?,?,?)", eventId, oid, amount, body, now());
            db.update(
                "UPDATE orders SET status='PAID',version=version+1,updated_at=? WHERE id=?",
                now(),
                oid);
            event(oid, kind, a.name(), Map.of("event_id", eventId, "amount_cents", amount));
            return Map.of("order_id", oid, "status", "PAID", "replayed", false);
          });
    } catch (DuplicateKeyException conflict) {
      throw new Problem("payment_event_conflict", 409);
    }
  }

  public Map<String, Object> advance(Actor a, String oid, int version, String target) {
    manager(a);
    var transitions =
        Map.of("PAID", "PREPARING", "PREPARING", "DELIVERING", "DELIVERING", "COMPLETED");
    return tx.execute(
        status -> {
          var o = order(a, oid, true);
          checkVersion(o, version);
          if (!Objects.equals(transitions.get(o.get("STATUS")), target) || target == null)
            throw new Problem("invalid_transition", 409);
          db.update(
              "UPDATE orders SET status=?,version=version+1,updated_at=? WHERE id=?",
              target,
              now(),
              oid);
          event(
              oid, "STATUS_CHANGED", a.name(), Map.of("before", o.get("STATUS"), "after", target));
          return order(a, oid, false);
        });
  }

  private void checkVersion(Map<String, Object> o, int version) {
    if (((Number) o.get("VERSION")).intValue() != version)
      throw new Problem("order_version_conflict", 409);
  }

  public Map<String, Object> cancel(Actor a, String oid, int version, String reason) {
    manager(a);
    if (reason == null || reason.isBlank() || reason.length() > 200)
      throw new Problem("cancel_reason_required", 422);
    return tx.execute(
        status -> {
          var o = order(a, oid, true);
          var prior = rows("SELECT response FROM cancellations WHERE order_id=?", oid);
          if (!prior.isEmpty()) {
            var result = decode((String) prior.get(0).get("RESPONSE"));
            result.put("replayed", true);
            return result;
          }
          checkVersion(o, version);
          if (!o.get("STATUS").equals("UNPAID")) throw new Problem("only_unpaid_cancellation", 409);
          db.update(
              "UPDATE orders SET status='CANCELLED',version=version+1,updated_at=? WHERE id=?",
              now(),
              oid);
          for (var item : rows("SELECT * FROM order_items WHERE order_id=? ORDER BY sku", oid)) {
            db.update(
                "UPDATE menu SET stock=stock+? WHERE sku=? AND shop_id=?",
                item.get("QUANTITY"),
                item.get("SKU"),
                a.shop());
            stockEntry(
                a,
                (String) item.get("SKU"),
                oid,
                ((Number) item.get("QUANTITY")).intValue(),
                "ORDER_CANCELLED");
          }
          String eventId = event(oid, "CANCELLED", a.name(), Map.of("reason", reason));
          var result = new LinkedHashMap<String, Object>();
          result.put("order_id", oid);
          result.put("event_id", eventId);
          result.put("status", "CANCELLED");
          result.put("replayed", false);
          db.update("INSERT INTO cancellations VALUES(?,?)", oid, encode(result));
          return result;
        });
  }

  public Map<String, Object> expire(Actor a) {
    manager(a);
    int changed = 0;
    var due =
        rows(
            "SELECT id,version FROM orders WHERE shop_id=? AND status='UNPAID' AND expires_at<=?"
                + " ORDER BY expires_at LIMIT 100",
            a.shop(),
            now());
    for (var o : due) {
      try {
        cancel(
            a,
            (String) o.get("ID"),
            ((Number) o.get("VERSION")).intValue(),
            "payment_deadline_expired");
        changed++;
      } catch (Problem race) {
        if (!Set.of("order_version_conflict", "only_unpaid_cancellation").contains(race.code))
          throw race;
      }
    }
    return Map.of("scanned", due.size(), "cancelled", changed);
  }

  String event(String oid, String kind, String actor, Object details) {
    String eid = id("EV-");
    String payload =
        encode(Map.of("event_id", eid, "order_id", oid, "kind", kind, "details", details));
    db.update(
        "INSERT INTO order_events(id,order_id,kind,actor,details,created_at) VALUES(?,?,?,?,?,?)",
        eid,
        oid,
        kind,
        actor,
        encode(details),
        now());
    db.update("INSERT INTO outbox(id,event_id,payload) VALUES(?,?,?)", id("OUT-"), eid, payload);
    long shop = db.queryForObject("SELECT shop_id FROM orders WHERE id=?", Long.class, oid);
    if (TransactionSynchronizationManager.isSynchronizationActive())
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              var hub = notices.getIfAvailable();
              if (hub != null) hub.broadcast(shop, payload);
            }
          });
    return eid;
  }

  void stockEntry(Actor a, String sku, String oid, int delta, String reason) {
    db.update(
        "INSERT INTO stock_ledger VALUES(?,?,?,?,?,?,?,?)",
        id("ST-"),
        sku,
        a.shop(),
        oid,
        delta,
        reason,
        a.name(),
        now());
  }

  public List<Map<String, Object>> events(Actor a, String oid) {
    order(a, oid, false);
    return rows("SELECT * FROM order_events WHERE order_id=? ORDER BY sequence", oid);
  }

  public List<Map<String, Object>> outbox(Actor a) {
    return rows(
        "SELECT b.* FROM outbox b JOIN order_events e ON e.id=b.event_id JOIN orders o ON"
            + " o.id=e.order_id WHERE o.shop_id=? ORDER BY b.id",
        a.shop());
  }

  public Map<String, Object> dispatch(Actor a, boolean failAfterDelivery) {
    var real = broker == null ? null : broker.getIfAvailable();
    if (real != null) return real.publish(a, failAfterDelivery);
    manager(a);
    int sent = 0;
    var pending =
        outbox(a).stream().filter(r -> !r.get("STATUS").equals("SENT")).limit(100).toList();
    for (var item : pending) {
      String eid = (String) item.get("EVENT_ID"),
          bid = (String) item.get("ID"),
          payload = (String) item.get("PAYLOAD");
      // Consumer receipt and publisher acknowledgement are separate commits, like a remote
      // delivery.
      tx.execute(
          status -> {
            var row = rows("SELECT id FROM outbox WHERE id=? FOR UPDATE", bid);
            db.update("UPDATE outbox SET attempts=attempts+1 WHERE id=?", bid);
            if (db.queryForObject(
                    "SELECT COUNT(*) FROM consumer_receipts WHERE event_id=?", Integer.class, eid)
                == 0) db.update("INSERT INTO consumer_receipts VALUES(?,?,?)", eid, payload, now());
            return null;
          });
      if (failAfterDelivery) throw new Problem("simulated_ack_lost_after_consumer_commit", 504);
      db.update("UPDATE outbox SET status='SENT' WHERE id=?", bid);
      sent++;
    }
    return Map.of("sent", sent, "consumer_mode", "local_simulation");
  }

  public Map<String, Object> stats(Actor a) {
    var states =
        rows(
            "SELECT status,COUNT(*) count FROM orders WHERE shop_id=? GROUP BY status ORDER BY"
                + " status",
            a.shop());
    Long paid =
        db.queryForObject(
            "SELECT COALESCE(SUM(p.amount_cents),0) FROM payments p JOIN orders o ON"
                + " o.id=p.order_id WHERE o.shop_id=?",
            Long.class,
            a.shop());
    return Map.of(
        "states",
        states,
        "paid_cents",
        paid,
        "outbox_pending",
        outbox(a).stream().filter(r -> !r.get("STATUS").equals("SENT")).count(),
        "mode",
        "synthetic_demo");
  }

  public String csv(Actor a) {
    StringBuilder out = new StringBuilder("order_id,status,total_cents,version\r\n");
    for (var row : orders(a))
      out.append(csvCell(row.get("ID")))
          .append(',')
          .append(csvCell(row.get("STATUS")))
          .append(',')
          .append(row.get("TOTAL_CENTS"))
          .append(',')
          .append(row.get("VERSION"))
          .append("\r\n");
    return out.toString();
  }

  static String csvCell(Object value) {
    String s = String.valueOf(value);
    if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;
    return "\"" + s.replace("\"", "\"\"") + "\"";
  }
}
