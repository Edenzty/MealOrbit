package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class CommerceController {
  final CommerceData d;
  final CatalogService catalog;
  final CustomerService customers;
  final ManagementService management;
  final ReportService reports;
  final NoticeHub notices;
  final ObjectProvider<OrderJobs> jobs;

  @org.springframework.beans.factory.annotation.Value("${takeaway.payment.mode:simulation_only}")
  String paymentMode;

  public CommerceController(
      CommerceData d,
      CatalogService catalog,
      CustomerService customers,
      ManagementService management,
      ReportService reports,
      NoticeHub notices,
      ObjectProvider<OrderJobs> jobs) {
    this.d = d;
    this.catalog = catalog;
    this.customers = customers;
    this.management = management;
    this.reports = reports;
    this.notices = notices;
    this.jobs = jobs;
  }

  record Cart(
      @Min(1) long shopId,
      @NotBlank String kind,
      @NotBlank String referenceId,
      @Min(0) @Max(20) int quantity,
      @Min(1) int expectedVersion) {}

  record Clear(@Min(1) long shopId, @Min(1) int expectedVersion) {}

  record Address(
      @NotBlank String contactName,
      @NotBlank String phone,
      @NotBlank String area,
      @NotBlank String detail,
      boolean primary,
      Integer expectedVersion) {}

  record Checkout(
      @Min(1) long shopId,
      @NotBlank String addressId,
      @Min(1) int addressVersion,
      @Min(1) int cartVersion,
      @Min(1) long expectedTotalCents,
      @Size(max = 300) String remark,
      @NotBlank @Size(min = 8, max = 100) String requestKey,
      boolean simulateTimeout) {}

  record Payment(@NotBlank @Size(min = 8, max = 100) String eventId) {}

  record Version(@Min(1) int expectedVersion) {}

  record Reason(@Min(1) int expectedVersion, @NotBlank @Size(max = 200) String reason) {}

  record Key(@NotBlank @Size(min = 8, max = 100) String requestKey) {}

  record Reorder(@Min(1) int expectedCartVersion) {}

  record Shop(
      @Min(1) int expectedVersion,
      boolean open,
      @Size(max = 300) String announcement,
      @Min(0) long deliveryFeeCents,
      @Min(0) long minimumCents) {}

  record Category(
      @NotBlank String name, @Min(0) int sort, boolean enabled, Integer expectedVersion) {}

  record Dish(
      @NotBlank String sku,
      @NotBlank String name,
      @NotBlank String categoryId,
      @Min(1) long priceCents,
      @Size(max = 500) String description,
      boolean onSale,
      @Min(0) int initialStock,
      Integer expectedVersion) {}

  record Stock(
      int delta,
      @Min(1) int expectedVersion,
      @NotBlank String reason,
      @NotBlank @Size(min = 8, max = 100) String requestKey) {}

  record Bundle(
      @NotBlank String name,
      @NotBlank String categoryId,
      @Min(1) long priceCents,
      @Size(max = 500) String description,
      boolean onSale,
      @NotEmpty @Valid List<OrderController.Line> components,
      Integer expectedVersion) {}

  record Employee(
      @NotBlank String username,
      @NotBlank String displayName,
      @NotBlank String password,
      @NotBlank String role) {}

  record Enabled(boolean enabled, @Min(1) int expectedVersion) {}

  @GetMapping("/public/shops")
  Object shops() {
    return catalog.shops();
  }

  @GetMapping("/public/info")
  Object info() {
    return Map.of("project", "takeaway-lab", "version", "0.3.0", "payment_mode", paymentMode);
  }

  @GetMapping("/public/catalog")
  Object catalog(@RequestParam long shopId) {
    return catalog.view(shopId);
  }

  @GetMapping("/customer/profile")
  Object profile(Authentication a) {
    var u = customer(a);
    return Map.of("username", u.username(), "role", u.role(), "payment_mode", paymentMode);
  }

  @GetMapping("/customer/cart")
  Object cart(Authentication a, @RequestParam long shopId) {
    return customers.cart(customer(a), shopId);
  }

  @PostMapping("/customer/cart")
  Object cart(Authentication a, @Valid @RequestBody Cart r) {
    return customers.setCart(
        customer(a), r.shopId(), r.kind(), r.referenceId(), r.quantity(), r.expectedVersion());
  }

  @PostMapping("/customer/cart/clear")
  Object clear(Authentication a, @Valid @RequestBody Clear r) {
    return customers.clearCart(customer(a), r.shopId(), r.expectedVersion());
  }

  @GetMapping("/customer/addresses")
  Object addresses(Authentication a) {
    return customers.addresses(customer(a));
  }

  @PostMapping("/customer/addresses")
  Object address(Authentication a, @Valid @RequestBody Address r) {
    return customers.saveAddress(
        customer(a), null, r.contactName(), r.phone(), r.area(), r.detail(), r.primary(), null);
  }

  @PutMapping("/customer/addresses/{id}")
  Object address(Authentication a, @PathVariable String id, @Valid @RequestBody Address r) {
    return customers.saveAddress(
        customer(a),
        id,
        r.contactName(),
        r.phone(),
        r.area(),
        r.detail(),
        r.primary(),
        r.expectedVersion());
  }

  @DeleteMapping("/customer/addresses/{id}")
  Object deleteAddress(Authentication a, @PathVariable String id, @RequestParam int version) {
    customers.deleteAddress(customer(a), id, version);
    return Map.of("deleted", true);
  }

  @PostMapping("/customer/checkout")
  Object checkout(Authentication a, @Valid @RequestBody Checkout r) {
    var response =
        customers.checkout(
            customer(a),
            r.shopId(),
            r.addressId(),
            r.addressVersion(),
            r.cartVersion(),
            r.expectedTotalCents(),
            r.remark() == null ? "" : r.remark(),
            r.requestKey());
    if (r.simulateTimeout() && !Boolean.TRUE.equals(response.get("replayed")))
      throw new OrderService.Problem("committed_response_timeout_retry_same_key", 504);
    return response;
  }

  @GetMapping("/customer/orders")
  Object history(
      Authentication a,
      @RequestParam(required = false) String status,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "20") int size) {
    return customers.history(customer(a), status, page, size);
  }

  @GetMapping("/customer/orders/{id}")
  Object order(Authentication a, @PathVariable String id) {
    return customers.order(customer(a), id);
  }

  @PostMapping("/customer/orders/{id}/pay")
  Object pay(Authentication a, @PathVariable String id, @Valid @RequestBody Payment r) {
    return customers.pay(customer(a), id, r.eventId());
  }

  @PostMapping("/customer/orders/{id}/cancel")
  Object cancel(Authentication a, @PathVariable String id, @Valid @RequestBody Reason r) {
    return customers.cancel(customer(a), id, r.expectedVersion(), r.reason());
  }

  @PostMapping("/customer/orders/{id}/receive")
  Object receive(Authentication a, @PathVariable String id, @Valid @RequestBody Version r) {
    return customers.receive(customer(a), id, r.expectedVersion());
  }

  @PostMapping("/customer/orders/{id}/remind")
  Object remind(Authentication a, @PathVariable String id, @Valid @RequestBody Key r) {
    return customers.remind(customer(a), id, r.requestKey());
  }

  @PostMapping("/customer/orders/{id}/reorder")
  Object reorder(Authentication a, @PathVariable String id, @Valid @RequestBody Reorder r) {
    return customers.reorder(customer(a), id, r.expectedCartVersion());
  }

  @GetMapping("/merchant/me")
  Object me(Authentication a) {
    var u = account(a);
    return Map.of("username", u.username(), "shop_id", u.shopId(), "role", u.role());
  }

  @GetMapping("/merchant/shop")
  Object shop(Authentication a) {
    return management.shop(account(a));
  }

  @PutMapping("/merchant/shop")
  Object shop(Authentication a, @Valid @RequestBody Shop r) {
    return management.setShop(
        manager(a),
        r.expectedVersion(),
        r.open(),
        r.announcement() == null ? "" : r.announcement(),
        r.deliveryFeeCents(),
        r.minimumCents());
  }

  @GetMapping("/merchant/categories")
  Object categories(Authentication a) {
    return management.categories(account(a));
  }

  @PostMapping("/merchant/categories")
  Object category(Authentication a, @Valid @RequestBody Category r) {
    return management.saveCategory(manager(a), null, r.name(), r.sort(), r.enabled(), null);
  }

  @PutMapping("/merchant/categories/{id}")
  Object category(Authentication a, @PathVariable String id, @Valid @RequestBody Category r) {
    return management.saveCategory(
        manager(a), id, r.name(), r.sort(), r.enabled(), r.expectedVersion());
  }

  @GetMapping("/merchant/dishes")
  Object dishes(Authentication a) {
    return management.dishes(account(a));
  }

  @PostMapping("/merchant/dishes")
  Object dish(Authentication a, @Valid @RequestBody Dish r) {
    return management.saveDish(
        manager(a),
        r.sku(),
        true,
        r.name(),
        r.categoryId(),
        r.priceCents(),
        r.description() == null ? "" : r.description(),
        r.onSale(),
        r.initialStock(),
        null);
  }

  @PutMapping("/merchant/dishes/{sku}")
  Object dish(Authentication a, @PathVariable String sku, @Valid @RequestBody Dish r) {
    if (!sku.equals(r.sku())) throw new OrderService.Problem("sku_path_mismatch", 422);
    return management.saveDish(
        manager(a),
        sku,
        false,
        r.name(),
        r.categoryId(),
        r.priceCents(),
        r.description() == null ? "" : r.description(),
        r.onSale(),
        r.initialStock(),
        r.expectedVersion());
  }

  @PostMapping("/merchant/dishes/{sku}/stock")
  Object stock(Authentication a, @PathVariable String sku, @Valid @RequestBody Stock r) {
    return management.adjustStock(
        manager(a), sku, r.delta(), r.expectedVersion(), r.reason(), r.requestKey());
  }

  @GetMapping("/merchant/bundles")
  Object bundles(Authentication a) {
    return management.bundles(account(a));
  }

  @PostMapping("/merchant/bundles")
  Object bundle(Authentication a, @Valid @RequestBody Bundle r) {
    return management.saveBundle(
        manager(a),
        null,
        r.name(),
        r.categoryId(),
        r.priceCents(),
        r.description() == null ? "" : r.description(),
        r.onSale(),
        r.components().stream().map(i -> new OrderService.Item(i.sku(), i.quantity())).toList(),
        null);
  }

  @PutMapping("/merchant/bundles/{id}")
  Object bundle(Authentication a, @PathVariable String id, @Valid @RequestBody Bundle r) {
    return management.saveBundle(
        manager(a),
        id,
        r.name(),
        r.categoryId(),
        r.priceCents(),
        r.description() == null ? "" : r.description(),
        r.onSale(),
        r.components().stream().map(i -> new OrderService.Item(i.sku(), i.quantity())).toList(),
        r.expectedVersion());
  }

  @GetMapping("/merchant/employees")
  Object employees(Authentication a) {
    return management.employees(manager(a));
  }

  @PostMapping("/merchant/employees")
  Object employee(Authentication a, @Valid @RequestBody Employee r) {
    return management.addEmployee(
        manager(a), r.username(), r.displayName(), r.password(), r.role());
  }

  @PutMapping("/merchant/employees/{username}")
  Object employee(Authentication a, @PathVariable String username, @Valid @RequestBody Enabled r) {
    return management.setEmployee(manager(a), username, r.enabled(), r.expectedVersion());
  }

  @GetMapping("/merchant/orders")
  Object orders(
      Authentication a,
      @RequestParam(required = false) String status,
      @RequestParam(defaultValue = "") String query,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "20") int size) {
    return management.orders(account(a), status, query, page, size);
  }

  @GetMapping("/merchant/orders/{id}")
  Object detail(Authentication a, @PathVariable String id) {
    return management.detail(account(a), id);
  }

  @PostMapping("/merchant/orders/{id}/accept")
  Object accept(Authentication a, @PathVariable String id, @Valid @RequestBody Version r) {
    writer(a);
    return d.orders.advance(OrderService.actor(a), id, r.expectedVersion(), "PREPARING");
  }

  @PostMapping("/merchant/orders/{id}/dispatch")
  Object dispatch(Authentication a, @PathVariable String id, @Valid @RequestBody Version r) {
    writer(a);
    return d.orders.advance(OrderService.actor(a), id, r.expectedVersion(), "DELIVERING");
  }

  @PostMapping("/merchant/orders/{id}/reject")
  Object reject(Authentication a, @PathVariable String id, @Valid @RequestBody Reason r) {
    return management.reject(writer(a), id, r.expectedVersion(), r.reason());
  }

  @PostMapping("/merchant/websocket-ticket")
  Object ticket(Authentication a) {
    return notices.ticket(a);
  }

  @GetMapping("/merchant/notifications")
  Object notifications(Authentication a, @RequestParam(defaultValue = "0") long after) {
    if (after < 0) throw new OrderService.Problem("invalid_cursor", 422);
    var u = account(a);
    return d.rows(
        "SELECT e.* FROM order_events e JOIN orders o ON o.id=e.order_id WHERE o.shop_id=? AND"
            + " e.sequence>? ORDER BY e.sequence LIMIT 100",
        u.shopId(),
        after);
  }

  @GetMapping("/merchant/reports")
  Object report(
      Authentication a,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {
    return reports.report(account(a), start, end);
  }

  @GetMapping("/merchant/reports.xlsx")
  ResponseEntity<byte[]> excel(
      Authentication a,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {
    return ResponseEntity.ok()
        .header("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        .header("Content-Disposition", "attachment; filename=takeaway-report.xlsx")
        .body(reports.excel(account(a), start, end));
  }

  @GetMapping("/merchant/stock-reconciliation")
  Object reconciliation(Authentication a) {
    return management.reconcile(account(a));
  }

  @GetMapping("/merchant/stock-ledger/{sku}")
  Object ledger(Authentication a, @PathVariable String sku) {
    return management.ledger(account(a), sku);
  }

  @GetMapping("/merchant/audit")
  Object audit(Authentication a) {
    return management.audit(manager(a));
  }

  @GetMapping("/merchant/system")
  Object system(Authentication a) throws Exception {
    var job = jobs.getIfAvailable();
    String database;
    try (var connection = d.db.getDataSource().getConnection()) {
      database = connection.getMetaData().getDatabaseProductName();
    }
    return Map.of(
        "database",
        database,
        "cache",
        catalog.cache.stats(),
        "jobs",
        job == null ? Map.of("enabled", false) : job.status(),
        "payment",
        paymentMode,
        "agent_dependency",
        false);
  }
}
