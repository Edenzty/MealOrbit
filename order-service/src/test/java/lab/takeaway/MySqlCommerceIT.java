package lab.takeaway;

import static lab.takeaway.CommerceData.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Explicit integration run only: -Dtest=MySqlCommerceIT, dedicated loopback _test DB. */
class MySqlCommerceIT extends CommerceTest {
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    String url = System.getenv("TAKEAWAY_TEST_DB_URL"),
        password = System.getenv("TAKEAWAY_TEST_DB_PASSWORD");
    if (url == null
        || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:13316/takeaway_v3_test\\?.+")
        || password == null)
      throw new IllegalStateException("explicit_loopback_test_database_required");
    r.add("spring.datasource.url", () -> url);
    r.add("spring.datasource.username", () -> "takeaway_app");
    r.add("spring.datasource.password", () -> password);
    r.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    r.add("spring.sql.init.schema-locations", () -> "classpath:schema-mysql.sql");
    r.add("spring.datasource.hikari.transaction-isolation", () -> "TRANSACTION_READ_COMMITTED");
    r.add("takeaway.cache.enabled", () -> "true");
  }

  @Test
  void realCacheHitVersionInvalidationAndDatabaseCheckout() {
    var first = catalog.view(1);
    var second = catalog.view(1);
    assertEquals("database", first.get("cache_source"));
    assertEquals("redis", second.get("cache_source"));
    add(alice, "DISH", "N01", 1);
    var before = customers.cart(alice, 1);
    management.saveDish(north, "N01", false, "更新的牛肉饭", "N-RICE", 3000, "新版菜单", true, 0, 1);
    var changed = catalog.view(1);
    assertEquals("database", changed.get("cache_source"));
    var dish =
        ((List<Map<String, Object>>) changed.get("dishes"))
            .stream().filter(i -> i.get("sku").equals("N01")).findFirst().orElseThrow();
    assertEquals(3000L, number(dish.get("price_cents")));
    problem(
        "price_changed_review_cart",
        () ->
            customers.checkout(
                alice,
                1,
                "ADDR-ALICE",
                1,
                num(before.get("version")),
                3000,
                "",
                "cache-stale-price"));
    assertEquals(20, stock("N01"));
    assertTrue(number(catalog.cache.stats().get("hits")) > 0);
    assertEquals(0L, number(catalog.cache.stats().get("failures")));
  }
}
