package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import java.sql.Timestamp;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class CustomerService {
  final CommerceData d;
  final CatalogService catalog;

  @org.springframework.beans.factory.annotation.Value("${takeaway.payment.mode:simulation_only}")
  String paymentMode;

  public CustomerService(CommerceData d, CatalogService catalog) {
    this.d = d;
    this.catalog = catalog;
  }

  void head(String customer, long shop) {
    catalog.shop(shop, false);
    if (d.db.queryForObject(
            "SELECT COUNT(*) FROM cart_heads WHERE customer_id=? AND shop_id=?",
            Integer.class,
            customer,
            shop)
        == 0)
      try {
        d.db.update("INSERT INTO cart_heads VALUES(?,?,1)", customer, shop);
      } catch (DuplicateKeyException race) {
      }
  }

  Map<String, Object> lockedHead(String customer, long shop) {
    return d.one(
        "SELECT * FROM cart_heads WHERE customer_id=? AND shop_id=? FOR UPDATE", customer, shop);
  }

  public Map<String, Object> cart(AccountUser user, long shop) {
    head(user.username(), shop);
    return cartData(user.username(), shop);
  }

  Map<String, Object> cartData(String customer, long shop) {
    var h = d.one("SELECT * FROM cart_heads WHERE customer_id=? AND shop_id=?", customer, shop);
    var lines = new ArrayList<Map<String, Object>>();
    long subtotal = 0;
    for (var raw :
        d.rows(
            "SELECT * FROM cart_lines WHERE customer_id=? AND shop_id=? ORDER BY kind,reference_id",
            customer,
            shop)) {
      var item = catalog.resolve(shop, text(raw.get("kind")), text(raw.get("reference_id")));
      int qty = integer(raw.get("quantity"));
      long unit = number(item.get("price_cents"));
      Map<String, Object> line = new LinkedHashMap<>();
      line.put("kind", raw.get("kind"));
      line.put("reference_id", raw.get("reference_id"));
      line.put("name", item.get("name"));
      line.put("quantity", qty);
      line.put("unit_cents", unit);
      line.put("subtotal_cents", unit * qty);
      line.put("available", item.get("available"));
      line.put("components", item.get("components"));
      lines.add(line);
      subtotal += unit * qty;
    }
    var store = catalog.shop(shop, false);
    long fee = lines.isEmpty() ? 0 : number(store.get("delivery_fee_cents"));
    return Map.of(
        "shop_id",
        shop,
        "version",
        h.get("version"),
        "items",
        lines,
        "subtotal_cents",
        subtotal,
        "delivery_fee_cents",
        fee,
        "total_cents",
        subtotal + fee,
        "open",
        integer(store.get("open_flag")) == 1,
        "minimum_cents",
        store.get("min_order_cents"));
  }

  public Map<String, Object> setCart(
      AccountUser user, long shop, String kind, String ref, int quantity, int expectedVersion) {
    if (quantity < 0 || quantity > 20) throw new OrderService.Problem("invalid_cart_quantity", 422);
    head(user.username(), shop);
    return d.tx.execute(
        status -> {
          var h = lockedHead(user.username(), shop);
          d.version(h, expectedVersion);
          var item = catalog.resolve(shop, kind, ref);
          if (quantity > 0 && !Boolean.TRUE.equals(item.get("available")))
            throw new OrderService.Problem("item_not_on_sale", 409);
          d.db.update(
              "DELETE FROM cart_lines WHERE customer_id=? AND shop_id=? AND kind=? AND"
                  + " reference_id=?",
              user.username(),
              shop,
              kind,
              ref);
          if (quantity > 0)
            d.db.update(
                "INSERT INTO cart_lines VALUES(?,?,?,?,?)",
                user.username(),
                shop,
                kind,
                ref,
                quantity);
          if (d.db.queryForObject(
                  "SELECT COUNT(*) FROM cart_lines WHERE customer_id=? AND shop_id=?",
                  Integer.class,
                  user.username(),
                  shop)
              > 10) throw new OrderService.Problem("cart_line_limit", 422);
          d.db.update(
              "UPDATE cart_heads SET version=version+1 WHERE customer_id=? AND shop_id=?",
              user.username(),
              shop);
          return cartData(user.username(), shop);
        });
  }

  public Map<String, Object> clearCart(AccountUser user, long shop, int expected) {
    head(user.username(), shop);
    return d.tx.execute(
        status -> {
          d.version(lockedHead(user.username(), shop), expected);
          d.db.update(
              "DELETE FROM cart_lines WHERE customer_id=? AND shop_id=?", user.username(), shop);
          d.db.update(
              "UPDATE cart_heads SET version=version+1 WHERE customer_id=? AND shop_id=?",
              user.username(),
              shop);
          return cartData(user.username(), shop);
        });
  }

  public List<Map<String, Object>> addresses(AccountUser user) {
    return d.rows(
        "SELECT * FROM addresses WHERE customer_id=? ORDER BY default_flag DESC,id",
        user.username());
  }

  public Map<String, Object> saveAddress(
      AccountUser user,
      String id,
      String name,
      String phone,
      String area,
      String detail,
      boolean primary,
      Integer expected) {
    name = required(name, 60);
    area = required(area, 120);
    detail = required(detail, 200);
    if (phone == null || !phone.matches("1[3-9][0-9]{9}"))
      throw new OrderService.Problem("invalid_phone", 422);
    final String contact = name, zone = area, street = detail;
    return d.tx.execute(
        status -> {
          d.one("SELECT username FROM accounts WHERE username=? FOR UPDATE", user.username());
          String addressId = id == null ? OrderService.id("ADDR-") : id;
          boolean isDefault = primary || addresses(user).isEmpty();
          if (id != null) {
            var row =
                d.one(
                    "SELECT * FROM addresses WHERE id=? AND customer_id=? FOR UPDATE",
                    id,
                    user.username());
            if (expected == null) throw new OrderService.Problem("address_version_required", 422);
            d.version(row, expected);
            isDefault |= integer(row.get("default_flag")) == 1;
          }
          if (isDefault)
            d.db.update("UPDATE addresses SET default_flag=0 WHERE customer_id=?", user.username());
          if (id == null)
            d.db.update(
                "INSERT INTO addresses VALUES(?,?,?,?,?,?,?,1)",
                addressId,
                user.username(),
                contact,
                phone,
                zone,
                street,
                isDefault ? 1 : 0);
          else
            d.db.update(
                "UPDATE addresses SET"
                    + " contact_name=?,phone=?,area=?,detail=?,default_flag=?,version=version+1"
                    + " WHERE id=? AND customer_id=?",
                contact,
                phone,
                zone,
                street,
                isDefault ? 1 : 0,
                addressId,
                user.username());
          return d.one(
              "SELECT * FROM addresses WHERE id=? AND customer_id=?", addressId, user.username());
        });
  }

  public void deleteAddress(AccountUser user, String id, int expected) {
    d.tx.execute(
        status -> {
          d.one("SELECT username FROM accounts WHERE username=? FOR UPDATE", user.username());
          var row =
              d.one(
                  "SELECT * FROM addresses WHERE id=? AND customer_id=? FOR UPDATE",
                  id,
                  user.username());
          d.version(row, expected);
          d.db.update("DELETE FROM addresses WHERE id=? AND customer_id=?", id, user.username());
          var remaining = addresses(user);
          if (!remaining.isEmpty()
              && remaining.stream().noneMatch(a -> integer(a.get("default_flag")) == 1))
            d.db.update(
                "UPDATE addresses SET default_flag=1,version=version+1 WHERE id=?",
                remaining.get(0).get("id"));
          return null;
        });
  }

  public Map<String, Object> checkout(
      AccountUser user,
      long shop,
      String addressId,
      int addressVersion,
      int cartVersion,
      long expectedTotal,
      String remark,
      String key) {
    if (key == null
        || key.length() < 8
        || key.length() > 100
        || remark == null
        || remark.length() > 300) throw new OrderService.Problem("invalid_checkout", 422);
    head(user.username(), shop);
    var actor = new OrderService.Actor(user.username(), shop, true);
    String body =
        d.orders.hash(List.of(shop, addressId, addressVersion, cartVersion, expectedTotal, remark));
    try {
      return d.tx.execute(
          status -> {
            var h = lockedHead(user.username(), shop);
            var prior = d.orders.receipt(actor, "checkout", key, body);
            if (prior != null) return prior;
            d.version(h, cartVersion);
            var shopBefore = catalog.shop(shop, false);
            if (integer(shopBefore.get("open_flag")) != 1)
              throw new OrderService.Problem("shop_closed", 409);
            var address =
                d.one(
                    "SELECT * FROM addresses WHERE id=? AND customer_id=? FOR UPDATE",
                    addressId,
                    user.username());
            d.version(address, addressVersion);
            var cart = cartData(user.username(), shop);
            var lines = (List<Map<String, Object>>) cart.get("items");
            if (lines.isEmpty()) throw new OrderService.Problem("cart_empty", 409);
            if (number(cart.get("subtotal_cents")) < number(shopBefore.get("min_order_cents")))
              throw new OrderService.Problem("below_minimum_order", 409);
            if (number(cart.get("total_cents")) != expectedTotal)
              throw new OrderService.Problem("price_changed_review_cart", 409);
            var quantities = new TreeMap<String, Integer>();
            for (var line : lines) {
              if (!Boolean.TRUE.equals(line.get("available")))
                throw new OrderService.Problem("item_not_on_sale", 409);
              var components = (Map<String, Integer>) line.get("components");
              for (var entry : components.entrySet())
                quantities.merge(
                    entry.getKey(), entry.getValue() * integer(line.get("quantity")), Integer::sum);
            }
            var items =
                quantities.entrySet().stream()
                    .map(e -> new OrderService.Item(e.getKey(), e.getValue()))
                    .toList();
            var created =
                d.orders.createQuoted(actor, items, key, expectedTotal, d.orders.hash(lines));
            String oid = text(created.get("order_id"));
            var shopCurrent = catalog.shop(shop, true);
            if (integer(shopCurrent.get("open_flag")) != 1
                || number(shopCurrent.get("catalog_version"))
                    != number(shopBefore.get("catalog_version")))
              throw new OrderService.Problem("catalog_changed_review_cart", 409);
            d.db.update(
                "INSERT INTO commerce_orders VALUES(?,?,?,?,?,NULL)",
                oid,
                user.username(),
                d.orders.encode(address),
                remark,
                cart.get("delivery_fee_cents"));
            int index = 0;
            for (var line : lines)
              d.db.update(
                  "INSERT INTO commerce_order_lines VALUES(?,?,?,?,?,?,?)",
                  oid,
                  ++index,
                  line.get("kind"),
                  line.get("reference_id"),
                  line.get("name"),
                  line.get("quantity"),
                  line.get("unit_cents"));
            d.db.update(
                "DELETE FROM cart_lines WHERE customer_id=? AND shop_id=?", user.username(), shop);
            d.db.update(
                "UPDATE cart_heads SET version=version+1 WHERE customer_id=? AND shop_id=?",
                user.username(),
                shop);
            var result = new LinkedHashMap<String, Object>(created);
            result.put("delivery_fee_cents", cart.get("delivery_fee_cents"));
            result.put("payment_mode", paymentMode);
            d.orders.saveReceipt(actor, "checkout", key, body, result);
            return result;
          });
    } catch (DuplicateKeyException race) {
      var prior = d.orders.receipt(actor, "checkout", key, body);
      if (prior != null) return prior;
      throw race;
    }
  }

  public Map<String, Object> order(AccountUser user, String oid) {
    var row =
        d.one(
            "SELECT o.*,c.address_snapshot,c.remark,c.delivery_fee_cents,c.last_reminded_at FROM"
                + " orders o JOIN commerce_orders c ON c.order_id=o.id WHERE o.id=? AND"
                + " c.customer_id=?",
            oid,
            user.username());
    row.put(
        "items",
        d.rows("SELECT * FROM commerce_order_lines WHERE order_id=? ORDER BY line_no", oid));
    row.put("address", d.orders.decode(text(row.remove("address_snapshot"))));
    row.put("refunds", d.rows("SELECT * FROM refunds WHERE order_id=?", oid));
    return row;
  }

  public Map<String, Object> history(AccountUser user, String status, int page, int size) {
    if (page < 1 || size < 1 || size > 50 || page > 10000)
      throw new OrderService.Problem("invalid_pagination", 422);
    if (status != null
        && !Set.of(
                "UNPAID", "PAID", "PREPARING", "DELIVERING", "COMPLETED", "CANCELLED", "REJECTED")
            .contains(status)) throw new OrderService.Problem("invalid_status", 422);
    var rows =
        d.rows(
            "SELECT o.* FROM orders o JOIN commerce_orders c ON c.order_id=o.id WHERE"
                + " c.customer_id=? AND (? IS NULL OR o.status=?) ORDER BY o.created_at DESC,o.id"
                + " LIMIT ? OFFSET ?",
            user.username(),
            status,
            status,
            size,
            (page - 1) * size);
    long total =
        d.db.queryForObject(
            "SELECT COUNT(*) FROM orders o JOIN commerce_orders c ON c.order_id=o.id WHERE"
                + " c.customer_id=? AND (? IS NULL OR o.status=?)",
            Long.class,
            user.username(),
            status,
            status);
    return Map.of("items", rows, "total", total, "page", page, "size", size);
  }

  OrderService.Actor internalActor(AccountUser user, String oid) {
    var row = order(user, oid);
    return new OrderService.Actor(user.username(), number(row.get("shop_id")), true);
  }

  public Object pay(AccountUser user, String oid, String eventId) {
    var row = order(user, oid);
    return d.orders.pay(internalActor(user, oid), oid, eventId, number(row.get("total_cents")));
  }

  public Object cancel(AccountUser user, String oid, int version, String reason) {
    return d.orders.cancel(internalActor(user, oid), oid, version, reason);
  }

  public Object receive(AccountUser user, String oid, int version) {
    return d.orders.advance(internalActor(user, oid), oid, version, "COMPLETED");
  }

  public Map<String, Object> remind(AccountUser user, String oid, String key) {
    if (key == null || key.length() < 8 || key.length() > 100)
      throw new OrderService.Problem("invalid_request_key", 422);
    var actor = internalActor(user, oid);
    String hash = d.orders.hash(oid);
    return d.tx.execute(
        status -> {
          var o = d.orders.order(actor, oid, true);
          var prior = d.orders.receipt(actor, "remind", key, hash);
          if (prior != null) return prior;
          if (!Set.of("PAID", "PREPARING", "DELIVERING").contains(o.get("STATUS")))
            throw new OrderService.Problem("reminder_state_conflict", 409);
          Timestamp last =
              d.db.queryForObject(
                  "SELECT last_reminded_at FROM commerce_orders WHERE order_id=?",
                  Timestamp.class,
                  oid);
          if (last != null && last.toLocalDateTime().isAfter(d.orders.now().minusSeconds(30)))
            throw new OrderService.Problem("reminder_rate_limited", 429);
          d.db.update(
              "UPDATE commerce_orders SET last_reminded_at=? WHERE order_id=?",
              d.orders.now(),
              oid);
          String eid =
              d.orders.event(
                  oid,
                  "CUSTOMER_REMINDER",
                  user.username(),
                  Map.of("note", "customer_requested_update"));
          var result = new LinkedHashMap<String, Object>();
          result.put("event_id", eid);
          result.put("order_id", oid);
          result.put("replayed", false);
          d.orders.saveReceipt(actor, "remind", key, hash, result);
          return result;
        });
  }

  public Map<String, Object> reorder(AccountUser user, String oid, int expectedCartVersion) {
    var row = order(user, oid);
    long shop = number(row.get("shop_id"));
    head(user.username(), shop);
    return d.tx.execute(
        status -> {
          d.version(lockedHead(user.username(), shop), expectedCartVersion);
          for (var line : (List<Map<String, Object>>) row.get("items")) {
            String kind = text(line.get("kind")), ref = text(line.get("reference_id"));
            if (!Boolean.TRUE.equals(catalog.resolve(shop, kind, ref).get("available")))
              throw new OrderService.Problem("item_not_on_sale", 409);
            Integer old =
                d.db.queryForObject(
                    "SELECT COALESCE(SUM(quantity),0) FROM cart_lines WHERE customer_id=? AND"
                        + " shop_id=? AND kind=? AND reference_id=?",
                    Integer.class,
                    user.username(),
                    shop,
                    kind,
                    ref);
            int quantity = old + integer(line.get("quantity"));
            if (quantity > 20) throw new OrderService.Problem("cart_quantity_limit", 409);
            d.db.update(
                "DELETE FROM cart_lines WHERE customer_id=? AND shop_id=? AND kind=? AND"
                    + " reference_id=?",
                user.username(),
                shop,
                kind,
                ref);
            d.db.update(
                "INSERT INTO cart_lines VALUES(?,?,?,?,?)",
                user.username(),
                shop,
                kind,
                ref,
                quantity);
          }
          if (d.db.queryForObject(
                  "SELECT COUNT(*) FROM cart_lines WHERE customer_id=? AND shop_id=?",
                  Integer.class,
                  user.username(),
                  shop)
              > 10) throw new OrderService.Problem("cart_line_limit", 409);
          d.db.update(
              "UPDATE cart_heads SET version=version+1 WHERE customer_id=? AND shop_id=?",
              user.username(),
              shop);
          return cartData(user.username(), shop);
        });
  }
}
