package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import java.util.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class ManagementService {
  final CommerceData d;
  final CatalogService catalog;
  final NoticeHub notices;

  public ManagementService(CommerceData d, CatalogService catalog, NoticeHub notices) {
    this.d = d;
    this.catalog = catalog;
    this.notices = notices;
  }

  public Map<String, Object> shop(AccountUser user) {
    return catalog.shop(user.shopId(), false);
  }

  public Map<String, Object> setShop(
      AccountUser user,
      int version,
      boolean open,
      String announcement,
      long delivery,
      long minimum) {
    if (delivery < 0
        || delivery > 5000
        || minimum < 0
        || minimum > 100000
        || announcement == null
        || announcement.length() > 300)
      throw new OrderService.Problem("invalid_shop_configuration", 422);
    return d.tx.execute(
        status -> {
          var before = catalog.shop(user.shopId(), true);
          d.version(before, version);
          d.db.update(
              "UPDATE shops SET"
                  + " open_flag=?,announcement=?,delivery_fee_cents=?,min_order_cents=?,version=version+1,catalog_version=catalog_version+1"
                  + " WHERE id=?",
              open ? 1 : 0,
              announcement,
              delivery,
              minimum,
              user.shopId());
          d.audit(
              user,
              "SHOP_UPDATED",
              String.valueOf(user.shopId()),
              Map.of("open", open, "delivery_fee_cents", delivery, "min_order_cents", minimum));
          return shop(user);
        });
  }

  public List<Map<String, Object>> categories(AccountUser user) {
    return d.rows("SELECT * FROM categories WHERE shop_id=? ORDER BY sort_order,id", user.shopId());
  }

  Map<String, Object> category(AccountUser user, String id) {
    return d.one("SELECT * FROM categories WHERE id=? AND shop_id=?", id, user.shopId());
  }

  public Map<String, Object> saveCategory(
      AccountUser user, String id, String name, int sort, boolean enabled, Integer version) {
    name = required(name, 100);
    if (sort < 0 || sort > 999) throw new OrderService.Problem("invalid_sort", 422);
    final String title = name;
    return d.tx.execute(
        status -> {
          String cid = id == null ? OrderService.id("CAT-") : id;
          if (id == null)
            d.db.update(
                "INSERT INTO categories VALUES(?,?,?,?,?,1)",
                cid,
                user.shopId(),
                title,
                sort,
                enabled ? 1 : 0);
          else {
            var before =
                d.one(
                    "SELECT * FROM categories WHERE id=? AND shop_id=? FOR UPDATE",
                    cid,
                    user.shopId());
            if (version == null) throw new OrderService.Problem("version_required", 422);
            d.version(before, version);
            d.db.update(
                "UPDATE categories SET name=?,sort_order=?,enabled=?,version=version+1 WHERE id=?",
                title,
                sort,
                enabled ? 1 : 0,
                cid);
          }
          catalog.changed(user.shopId());
          d.audit(user, "CATEGORY_SAVED", cid, Map.of("name", title, "enabled", enabled));
          return category(user, cid);
        });
  }

  public List<Map<String, Object>> dishes(AccountUser user) {
    return d.rows(
        "SELECT m.*,c.name AS category_name FROM menu m LEFT JOIN categories c ON"
            + " c.id=m.category_id WHERE m.shop_id=? ORDER BY m.sku",
        user.shopId());
  }

  public Map<String, Object> saveDish(
      AccountUser user,
      String sku,
      boolean create,
      String name,
      String category,
      long price,
      String description,
      boolean onSale,
      int initialStock,
      Integer version) {
    name = required(name, 120);
    if (sku == null
        || !sku.matches("[A-Za-z0-9_-]{2,50}")
        || price < 1
        || price > 100000
        || description == null
        || description.length() > 500
        || initialStock < 0
        || initialStock > 100000) throw new OrderService.Problem("invalid_dish", 422);
    final String title = name;
    return d.tx.execute(
        status -> {
          category(user, category);
          if (create) {
            d.db.update(
                "INSERT INTO"
                    + " menu(sku,shop_id,name,price_cents,stock,category_id,sale_status,description,version)"
                    + " VALUES(?,?,?,?,?,?,?,?,1)",
                sku,
                user.shopId(),
                title,
                price,
                initialStock,
                category,
                onSale ? "ON" : "OFF",
                description);
            d.orders.stockEntry(
                new OrderService.Actor(user.username(), user.shopId(), true),
                sku,
                null,
                initialStock,
                "OPENING_BALANCE");
          } else {
            var before =
                d.one(
                    "SELECT * FROM menu WHERE sku=? AND shop_id=? FOR UPDATE", sku, user.shopId());
            if (version == null) throw new OrderService.Problem("version_required", 422);
            d.version(before, version);
            d.db.update(
                "UPDATE menu SET"
                    + " name=?,price_cents=?,category_id=?,sale_status=?,description=?,version=version+1"
                    + " WHERE sku=?",
                title,
                price,
                category,
                onSale ? "ON" : "OFF",
                description,
                sku);
          }
          catalog.changed(user.shopId());
          d.audit(
              user,
              "DISH_SAVED",
              sku,
              Map.of("price_cents", price, "on_sale", onSale, "category_id", category));
          return d.one("SELECT * FROM menu WHERE sku=? AND shop_id=?", sku, user.shopId());
        });
  }

  public Map<String, Object> adjustStock(
      AccountUser user, String sku, int delta, int version, String reason, String key) {
    reason = required(reason, 80);
    if (delta == 0
        || delta < -10000
        || delta > 10000
        || key == null
        || key.length() < 8
        || key.length() > 100) throw new OrderService.Problem("invalid_stock_adjustment", 422);
    final String note = reason;
    var actor = new OrderService.Actor(user.username(), user.shopId(), true);
    String body = d.orders.hash(List.of(sku, delta, version, note));
    return d.tx.execute(
        status -> {
          var row =
              d.one("SELECT * FROM menu WHERE sku=? AND shop_id=? FOR UPDATE", sku, user.shopId());
          var prior = d.orders.receipt(actor, "stock", key, body);
          if (prior != null) return prior;
          d.version(row, version);
          if (d.db.update(
                  "UPDATE menu SET stock=stock+?,version=version+1 WHERE sku=? AND stock+?>=0",
                  delta,
                  sku,
                  delta)
              != 1) throw new OrderService.Problem("stock_below_zero", 409);
          d.orders.stockEntry(actor, sku, null, delta, "MANUAL_ADJUSTMENT");
          d.audit(user, "STOCK_ADJUSTED", sku, Map.of("delta", delta, "reason", note));
          var result = new LinkedHashMap<String, Object>();
          result.put("sku", sku);
          result.put("stock", integer(row.get("stock")) + delta);
          result.put("replayed", false);
          d.orders.saveReceipt(actor, "stock", key, body, result);
          return result;
        });
  }

  public List<Map<String, Object>> bundles(AccountUser user) {
    var rows = d.rows("SELECT * FROM bundles WHERE shop_id=? ORDER BY id", user.shopId());
    for (var row : rows)
      row.put(
          "components",
          d.rows(
              "SELECT bi.*,m.name FROM bundle_items bi JOIN menu m ON m.sku=bi.sku WHERE"
                  + " bundle_id=? ORDER BY sku",
              row.get("id")));
    return rows;
  }

  public Map<String, Object> saveBundle(
      AccountUser user,
      String id,
      String name,
      String category,
      long price,
      String description,
      boolean onSale,
      List<OrderService.Item> items,
      Integer version) {
    name = required(name, 120);
    if (price < 1
        || price > 300000
        || description == null
        || description.length() > 500
        || items == null
        || items.isEmpty()
        || items.size() > 10) throw new OrderService.Problem("invalid_bundle", 422);
    var seen = new HashSet<String>();
    for (var item : items)
      if (item == null
          || item.sku() == null
          || !seen.add(item.sku())
          || item.quantity() < 1
          || item.quantity() > 5) throw new OrderService.Problem("invalid_bundle_items", 422);
    final String title = name;
    return d.tx.execute(
        status -> {
          category(user, category);
          for (var item : items)
            d.one("SELECT sku FROM menu WHERE sku=? AND shop_id=?", item.sku(), user.shopId());
          String bid = id == null ? OrderService.id("BND-") : id;
          if (id == null)
            d.db.update(
                "INSERT INTO bundles VALUES(?,?,?,?,?,?,?,1)",
                bid,
                user.shopId(),
                category,
                title,
                price,
                onSale ? "ON" : "OFF",
                description);
          else {
            var before =
                d.one(
                    "SELECT * FROM bundles WHERE id=? AND shop_id=? FOR UPDATE",
                    bid,
                    user.shopId());
            if (version == null) throw new OrderService.Problem("version_required", 422);
            d.version(before, version);
            d.db.update(
                "UPDATE bundles SET"
                    + " category_id=?,name=?,price_cents=?,sale_status=?,description=?,version=version+1"
                    + " WHERE id=?",
                category,
                title,
                price,
                onSale ? "ON" : "OFF",
                description,
                bid);
          }
          d.db.update("DELETE FROM bundle_items WHERE bundle_id=?", bid);
          for (var item : items)
            d.db.update("INSERT INTO bundle_items VALUES(?,?,?)", bid, item.sku(), item.quantity());
          catalog.changed(user.shopId());
          d.audit(user, "BUNDLE_SAVED", bid, Map.of("name", title, "price_cents", price));
          return d.one("SELECT * FROM bundles WHERE id=?", bid);
        });
  }

  public List<Map<String, Object>> employees(AccountUser user) {
    return d.rows(
        "SELECT username,display_name,role,enabled,version FROM accounts WHERE shop_id=? AND"
            + " role<>'CUSTOMER' ORDER BY username",
        user.shopId());
  }

  public Map<String, Object> addEmployee(
      AccountUser user, String username, String display, String password, String role) {
    if (username == null
        || !username.matches("[a-z][a-z0-9_]{2,30}")
        || password == null
        || password.length() < 10
        || password.length() > 100
        || !Set.of("STAFF", "VIEWER").contains(role))
      throw new OrderService.Problem("invalid_employee", 422);
    String title = required(display, 100), hash = new BCryptPasswordEncoder().encode(password);
    return d.tx.execute(
        status -> {
          d.db.update(
              "INSERT INTO accounts VALUES(?,?,?,?,?,1,1)",
              username,
              hash,
              title,
              role,
              user.shopId());
          d.audit(user, "EMPLOYEE_CREATED", username, Map.of("role", role));
          return Map.of(
              "username",
              username,
              "display_name",
              title,
              "role",
              role,
              "enabled",
              1,
              "version",
              1);
        });
  }

  public Map<String, Object> setEmployee(
      AccountUser user, String username, boolean enabled, int version) {
    return d.tx.execute(
        status -> {
          var row =
              d.one(
                  "SELECT username,role,version FROM accounts WHERE username=? AND shop_id=? FOR"
                      + " UPDATE",
                  username,
                  user.shopId());
          if (!Set.of("STAFF", "VIEWER").contains(row.get("role")))
            throw new OrderService.Problem("cannot_modify_manager", 403);
          d.version(row, version);
          d.db.update(
              "UPDATE accounts SET enabled=?,version=version+1 WHERE username=?",
              enabled ? 1 : 0,
              username);
          d.audit(user, "EMPLOYEE_STATUS", username, Map.of("enabled", enabled));
          if (!enabled)
            org.springframework.transaction.support.TransactionSynchronizationManager
                .registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                      public void afterCommit() {
                        notices.disconnect(username);
                      }
                    });
          return Map.of("username", username, "enabled", enabled ? 1 : 0, "version", version + 1);
        });
  }

  public Map<String, Object> orders(
      AccountUser user, String state, String query, int page, int size) {
    if (page < 1 || size < 1 || size > 100 || page > 10000 || query == null || query.length() > 100)
      throw new OrderService.Problem("invalid_pagination", 422);
    if (state != null
        && !Set.of(
                "UNPAID", "PAID", "PREPARING", "DELIVERING", "COMPLETED", "CANCELLED", "REJECTED")
            .contains(state)) throw new OrderService.Problem("invalid_status", 422);
    String term = "%" + query.replace("%", "\\%").replace("_", "\\_") + "%";
    var rows =
        d.rows(
            "SELECT o.*,c.customer_id,c.remark FROM orders o LEFT JOIN commerce_orders c ON"
                + " c.order_id=o.id WHERE o.shop_id=? AND (? IS NULL OR o.status=?) AND o.id LIKE ?"
                + " ORDER BY o.created_at DESC,o.id LIMIT ? OFFSET ?",
            user.shopId(),
            state,
            state,
            term,
            size,
            (page - 1) * size);
    long total =
        d.db.queryForObject(
            "SELECT COUNT(*) FROM orders o WHERE o.shop_id=? AND (? IS NULL OR o.status=?) AND o.id"
                + " LIKE ?",
            Long.class,
            user.shopId(),
            state,
            state,
            term);
    return Map.of("items", rows, "total", total, "page", page, "size", size);
  }

  public Map<String, Object> detail(AccountUser user, String id) {
    var row = d.one("SELECT * FROM orders WHERE id=? AND shop_id=?", id, user.shopId());
    var commerce = d.rows("SELECT * FROM commerce_orders WHERE order_id=?", id);
    if (!commerce.isEmpty()) {
      row.put("address", d.orders.decode(text(commerce.get(0).get("address_snapshot"))));
      row.put("remark", commerce.get(0).get("remark"));
      row.put("customer", commerce.get(0).get("customer_id"));
    }
    var lines = d.rows("SELECT * FROM commerce_order_lines WHERE order_id=? ORDER BY line_no", id);
    row.put(
        "items",
        lines.isEmpty()
            ? d.rows(
                "SELECT oi.*,m.name FROM order_items oi JOIN menu m ON m.sku=oi.sku WHERE"
                    + " order_id=?",
                id)
            : lines);
    row.put("events", d.rows("SELECT * FROM order_events WHERE order_id=? ORDER BY sequence", id));
    row.put("refunds", d.rows("SELECT * FROM refunds WHERE order_id=?", id));
    return row;
  }

  public Map<String, Object> reject(AccountUser user, String oid, int version, String reason) {
    if (d.db.queryForObject(
            "SELECT COUNT(*) FROM sandbox_payments WHERE order_id=?", Integer.class, oid)
        > 0) throw new OrderService.Problem("use_sandbox_refund_endpoint", 409);
    reason = required(reason, 200);
    final String note = reason;
    var actor = new OrderService.Actor(user.username(), user.shopId(), true);
    return d.tx.execute(
        status -> {
          var order = d.orders.order(actor, oid, true);
          var old = d.rows("SELECT * FROM refunds WHERE order_id=?", oid);
          if (!old.isEmpty())
            return Map.of(
                "order_id", oid, "event_id", old.get(0).get("event_id"), "replayed", true);
          if (integer(order.get("VERSION")) != version)
            throw new OrderService.Problem("order_version_conflict", 409);
          if (!order.get("STATUS").equals("PAID"))
            throw new OrderService.Problem("only_unaccepted_paid_order_can_reject", 409);
          d.db.update(
              "UPDATE orders SET status='REJECTED',version=version+1,updated_at=? WHERE id=?",
              d.orders.now(),
              oid);
          for (var item : d.rows("SELECT * FROM order_items WHERE order_id=? ORDER BY sku", oid)) {
            d.db.update(
                "UPDATE menu SET stock=stock+? WHERE sku=?", item.get("quantity"), item.get("sku"));
            d.orders.stockEntry(
                actor,
                text(item.get("sku")),
                oid,
                integer(item.get("quantity")),
                "MERCHANT_REJECTED");
          }
          String eid =
              d.orders.event(
                  oid,
                  "REFUND_SIMULATED",
                  user.username(),
                  Map.of(
                      "reason",
                      note,
                      "amount_cents",
                      order.get("TOTAL_CENTS"),
                      "mode",
                      "simulation_only"));
          d.db.update(
              "INSERT INTO refunds VALUES(?,?,?,?,?)",
              oid,
              eid,
              order.get("TOTAL_CENTS"),
              note,
              d.orders.now());
          d.audit(user, "ORDER_REJECTED", oid, Map.of("reason", note));
          return Map.of(
              "order_id",
              oid,
              "event_id",
              eid,
              "replayed",
              false,
              "refund_mode",
              "simulation_only");
        });
  }

  public List<Map<String, Object>> ledger(AccountUser user, String sku) {
    d.one("SELECT sku FROM menu WHERE sku=? AND shop_id=?", sku, user.shopId());
    return d.rows(
        "SELECT * FROM stock_ledger WHERE sku=? AND shop_id=? ORDER BY created_at,id",
        sku,
        user.shopId());
  }

  public Map<String, Object> reconcile(AccountUser user) {
    var items =
        d.rows(
            "SELECT m.sku,m.name,m.stock,COALESCE(SUM(l.delta),0) AS ledger_stock FROM menu m LEFT"
                + " JOIN stock_ledger l ON l.sku=m.sku AND l.shop_id=m.shop_id WHERE m.shop_id=?"
                + " GROUP BY m.sku,m.name,m.stock ORDER BY m.sku",
            user.shopId());
    return Map.of(
        "items",
        items,
        "mismatches",
        items.stream()
            .filter(i -> number(i.get("stock")) != number(i.get("ledger_stock")))
            .count());
  }

  public List<Map<String, Object>> audit(AccountUser user) {
    return d.rows(
        "SELECT * FROM admin_audit WHERE shop_id=? ORDER BY created_at DESC,id LIMIT 100",
        user.shopId());
  }
}
