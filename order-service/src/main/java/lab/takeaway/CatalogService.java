package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import java.util.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class CatalogService {
  final CommerceData d;
  final CatalogCache cache;

  public CatalogService(CommerceData d, CatalogCache cache) {
    this.d = d;
    this.cache = cache;
    seed();
  }

  void seed() {
    d.tx.execute(
        status -> {
          if (d.db.queryForObject("SELECT COUNT(*) FROM shops", Integer.class) == 0) {
            d.db.update(
                "INSERT INTO shops"
                    + " VALUES(1,'饭点引力·北店','到饭点，向好吃的靠近',1,200,1000,1,1),(2,'饭点引力·南店','一碗热饭，认真对待日常',1,200,1000,1,1)");
            d.db.update(
                "INSERT INTO categories"
                    + " VALUES('N-RICE',1,'招牌饭食',1,1,1),('N-SNACK',1,'小食饮品',2,1,1),('N-COMBO',1,'人气套餐',3,1,1),('S-RICE',2,'招牌饭食',1,1,1)");
            d.db.update("UPDATE menu SET category_id='S-RICE' WHERE shop_id=2");
            d.db.update(
                "INSERT INTO menu(sku,shop_id,name,price_cents,stock,category_id,description)"
                    + " VALUES('N03',1,'柠檬红茶',600,30,'N-SNACK','清爽茶香，配餐更合适'),('N04',1,'香酥鸡块',1000,30,'N-SNACK','外酥里嫩，热乎小食'),('N05',1,'黑椒鸡腿饭',2600,30,'N-RICE','黑椒酱汁搭配时蔬'),('S02',2,'南店柠檬茶',600,30,'S-RICE','清爽饮品')");
            d.db.update(
                "INSERT INTO bundles"
                    + " VALUES('B01',1,'N-COMBO','牛肉饭安心套餐',3200,'ON','番茄牛肉饭＋柠檬红茶',1),('B02',1,'N-COMBO','鸡肉饭双享套餐',3100,'ON','菌菇鸡肉饭＋香酥鸡块',1)");
            d.db.update(
                "INSERT INTO bundle_items"
                    + " VALUES('B01','N01',1),('B01','N03',1),('B02','N02',1),('B02','N04',1)");
          }
          // Rename only known demo defaults; preserve custom store names and all order history.
          for (var rename :
              List.of(new Object[] {"饭点引力·北店", 1L, "餐序·北店"}, new Object[] {"饭点引力·南店", 2L, "餐序·南店"}))
            d.db.update(
                "UPDATE shops SET name=?,catalog_version=catalog_version+1 WHERE id=? AND name=?",
                rename);
          if (d.db.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class) == 0) {
            String hash = new BCryptPasswordEncoder().encode("TakeawayDemo!2026");
            for (Object[] account :
                List.of(
                    new Object[] {"north", "北店店长", "MANAGER", 1},
                    new Object[] {"south", "南店店长", "MANAGER", 2},
                    new Object[] {"viewer", "北店只读", "VIEWER", 1},
                    new Object[] {"staff", "北店店员", "STAFF", 1},
                    new Object[] {"alice", "小序", "CUSTOMER", 0},
                    new Object[] {"bob", "小餐", "CUSTOMER", 0}))
              d.db.update(
                  "INSERT INTO accounts VALUES(?,?,?,?,?,1,1)",
                  account[0],
                  hash,
                  account[1],
                  account[2],
                  account[3]);
            for (String customer : List.of("alice", "bob"))
              for (long shop : List.of(1L, 2L))
                d.db.update("INSERT INTO cart_heads VALUES(?,?,1)", customer, shop);
            d.db.update(
                "INSERT INTO addresses"
                    + " VALUES('ADDR-ALICE','alice','示例收件人','13800000000','示例市示例区','示例路1号（虚构地址）',1,1),('ADDR-BOB','bob','示例收件人','13900000000','示例市示例区','示例路2号（虚构地址）',1,1)");
          }
          for (var item : d.rows("SELECT * FROM menu"))
            if (d.db.queryForObject(
                    "SELECT COUNT(*) FROM stock_ledger WHERE sku=?", Integer.class, item.get("sku"))
                == 0)
              d.orders.stockEntry(
                  new OrderService.Actor("_bootstrap", number(item.get("shop_id")), true),
                  text(item.get("sku")),
                  null,
                  integer(item.get("stock")),
                  "OPENING_BALANCE");
          return null;
        });
  }

  public List<Map<String, Object>> shops() {
    return d.rows(
        "SELECT id,name,announcement,open_flag,delivery_fee_cents,min_order_cents,version FROM"
            + " shops ORDER BY id");
  }

  Map<String, Object> shop(long shop, boolean lock) {
    return d.one("SELECT * FROM shops WHERE id=?" + (lock ? " FOR UPDATE" : ""), shop);
  }

  void changed(long shop) {
    d.db.update("UPDATE shops SET catalog_version=catalog_version+1 WHERE id=?", shop);
  }

  public Map<String, Object> view(long shopId) {
    var shop = shop(shopId, false);
    long version = number(shop.get("catalog_version"));
    var result =
        cache.get(
            shopId,
            version,
            () -> {
              Map<String, Object> value = new LinkedHashMap<>();
              value.put("shop", shop);
              value.put("catalog_version", version);
              value.put(
                  "categories",
                  d.rows(
                      "SELECT * FROM categories WHERE shop_id=? AND enabled=1 ORDER BY"
                          + " sort_order,id",
                      shopId));
              value.put(
                  "dishes",
                  d.rows(
                      "SELECT m.* FROM menu m JOIN categories c ON c.id=m.category_id WHERE"
                          + " m.shop_id=? AND m.sale_status='ON' AND c.enabled=1 ORDER BY"
                          + " c.sort_order,m.sku",
                      shopId));
              var bundles =
                  d.rows(
                      "SELECT b.* FROM bundles b JOIN categories c ON c.id=b.category_id WHERE"
                          + " b.shop_id=? AND b.sale_status='ON' AND c.enabled=1 ORDER BY b.id",
                      shopId);
              for (var bundle : bundles)
                bundle.put(
                    "components",
                    d.rows(
                        "SELECT bi.sku,bi.quantity,m.name FROM bundle_items bi JOIN menu m ON"
                            + " m.sku=bi.sku WHERE bi.bundle_id=? ORDER BY bi.sku",
                        bundle.get("id")));
              value.put("bundles", bundles);
              return value;
            });
    // Volatile inventory is read separately; cached metadata is never a stock reservation.
    Map<String, Map<String, Object>> stocks = new HashMap<>();
    for (var item :
        d.rows(
            "SELECT m.sku,m.stock,m.sale_status,c.enabled AS category_enabled FROM menu m JOIN"
                + " categories c ON c.id=m.category_id WHERE m.shop_id=?",
            shopId)) stocks.put(text(item.get("sku")), item);
    for (var dish : (List<Map<String, Object>>) result.get("dishes")) {
      var stock = stocks.get(text(dish.get("sku")));
      dish.put("stock", stock == null ? 0 : stock.get("stock"));
      dish.put(
          "available",
          stock != null
              && integer(stock.get("stock")) > 0
              && stock.get("sale_status").equals("ON"));
    }
    for (var bundle : (List<Map<String, Object>>) result.get("bundles")) {
      int available = Integer.MAX_VALUE;
      for (var component : (List<Map<String, Object>>) bundle.get("components")) {
        var stock = stocks.get(text(component.get("sku")));
        available =
            Math.min(
                available,
                stock != null
                        && stock.get("sale_status").equals("ON")
                        && integer(stock.get("category_enabled")) == 1
                    ? integer(stock.get("stock")) / integer(component.get("quantity"))
                    : 0);
      }
      bundle.put("stock", available == Integer.MAX_VALUE ? 0 : available);
      bundle.put("available", available > 0 && available < Integer.MAX_VALUE);
    }
    return result;
  }

  Map<String, Object> resolve(long shop, String kind, String id) {
    if (!Set.of("DISH", "BUNDLE").contains(kind))
      throw new OrderService.Problem("invalid_cart_kind", 422);
    String sql =
        kind.equals("DISH")
            ? "SELECT m.*,c.enabled AS category_enabled FROM menu m JOIN categories c ON"
                + " c.id=m.category_id WHERE m.sku=? AND m.shop_id=?"
            : "SELECT b.*,c.enabled AS category_enabled FROM bundles b JOIN categories c ON"
                + " c.id=b.category_id WHERE b.id=? AND b.shop_id=?";
    var row = d.one(sql, id, shop);
    var components = new TreeMap<String, Integer>();
    boolean available =
        row.get("sale_status").equals("ON") && integer(row.get("category_enabled")) == 1;
    if (kind.equals("DISH")) components.put(id, 1);
    else {
      for (var component :
          d.rows(
              "SELECT bi.*,m.shop_id,m.sale_status,c.enabled FROM bundle_items bi JOIN menu m ON"
                  + " m.sku=bi.sku JOIN categories c ON c.id=m.category_id WHERE bi.bundle_id=?"
                  + " ORDER BY bi.sku",
              id)) {
        components.put(text(component.get("sku")), integer(component.get("quantity")));
        available &=
            number(component.get("shop_id")) == shop
                && component.get("sale_status").equals("ON")
                && integer(component.get("enabled")) == 1;
      }
      if (components.isEmpty()) available = false;
    }
    row.put("components", components);
    row.put("available", available);
    return row;
  }
}
