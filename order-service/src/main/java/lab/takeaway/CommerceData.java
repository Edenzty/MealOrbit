package lab.takeaway;

import java.sql.Timestamp;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class CommerceData {
  final JdbcTemplate db;
  final TransactionTemplate tx;
  final OrderService orders;

  public CommerceData(JdbcTemplate db, TransactionTemplate tx, OrderService orders) {
    this.db = db;
    this.tx = tx;
    this.orders = orders;
  }

  List<Map<String, Object>> rows(String sql, Object... args) {
    return db.queryForList(sql, args).stream()
        .map(
            row -> {
              Map<String, Object> clean = new LinkedHashMap<>();
              row.forEach(
                  (k, v) ->
                      clean.put(
                          k.toLowerCase(Locale.ROOT),
                          v instanceof Timestamp t ? t.toLocalDateTime().toString() + "Z" : v));
              return clean;
            })
        .toList();
  }

  Map<String, Object> one(String sql, Object... args) {
    var rows = rows(sql, args);
    if (rows.isEmpty()) throw new OrderService.Problem("resource_not_found", 404);
    return rows.get(0);
  }

  static long number(Object value) {
    return ((Number) value).longValue();
  }

  static int integer(Object value) {
    return ((Number) value).intValue();
  }

  static String text(Object value) {
    return String.valueOf(value);
  }

  static AccountUser account(Authentication auth) {
    if (!(auth.getPrincipal() instanceof AccountUser user))
      throw new OrderService.Problem("account_required", 403);
    return user;
  }

  static AccountUser manager(Authentication auth) {
    var user = account(auth);
    if (!user.role().equals("MANAGER")) throw new OrderService.Problem("manager_required", 403);
    return user;
  }

  static AccountUser customer(Authentication auth) {
    var user = account(auth);
    if (!user.role().equals("CUSTOMER")) throw new OrderService.Problem("customer_required", 403);
    return user;
  }

  static AccountUser writer(Authentication auth) {
    var user = account(auth);
    if (!Set.of("MANAGER", "STAFF").contains(user.role()))
      throw new OrderService.Problem("order_operator_required", 403);
    return user;
  }

  void audit(AccountUser user, String operation, String target, Object details) {
    db.update(
        "INSERT INTO admin_audit VALUES(?,?,?,?,?,?,?)",
        OrderService.id("AUD-"),
        user.shopId(),
        user.username(),
        operation,
        target,
        orders.encode(details),
        orders.now());
  }

  void version(Map<String, Object> row, int expected) {
    if (integer(row.get("version")) != expected)
      throw new OrderService.Problem("resource_version_changed", 409);
  }

  static String required(String s, int maximum) {
    if (s == null || s.isBlank() || s.length() > maximum)
      throw new OrderService.Problem("invalid_text", 422);
    return s.trim();
  }
}
