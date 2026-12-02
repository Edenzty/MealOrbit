package lab.takeaway;

import static lab.takeaway.OrderService.actor;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class OrderController {
  private final OrderService service;

  @org.springframework.beans.factory.annotation.Value("${takeaway.payment.mode:simulation_only}")
  String paymentMode;

  public OrderController(OrderService service) {
    this.service = service;
  }

  record Checkout(
      @NotEmpty @Size(max = 10) List<@Valid Line> items,
      @NotBlank @Size(min = 8, max = 100) String requestKey,
      boolean simulateTimeout) {}

  record Line(@NotBlank String sku, @Min(1) @Max(20) int quantity) {}

  record Payment(@NotBlank @Size(min = 8, max = 100) String eventId, @Min(1) long amountCents) {}

  record Advance(@Min(1) int expectedVersion, @NotBlank String target) {}

  record Cancel(@Min(1) int expectedVersion, @NotBlank @Size(max = 200) String reason) {}

  record Dispatch(boolean simulateAckLost) {}

  @GetMapping("/config")
  public Object config(Authentication a) {
    return Map.of(
        "name",
        "饭点引力外卖与订单平台",
        "actor",
        actor(a),
        "framework",
        "Spring Boot 3 / JDBC / H2",
        "payment",
        paymentMode,
        "agent_dependency",
        false);
  }

  @GetMapping("/menu")
  public Object menu(Authentication a) {
    return service.menu(actor(a));
  }

  @GetMapping("/orders")
  public Object orders(Authentication a) {
    return service.orders(actor(a));
  }

  @GetMapping("/orders/{id}")
  public Object order(Authentication a, @PathVariable String id) {
    return service.order(actor(a), id, false);
  }

  @GetMapping("/orders/{id}/events")
  public Object events(Authentication a, @PathVariable String id) {
    return service.events(actor(a), id);
  }

  @PostMapping("/orders")
  public Object checkout(Authentication a, @Valid @RequestBody Checkout request) {
    var result =
        service.create(
            actor(a),
            request.items().stream()
                .map(i -> new OrderService.Item(i.sku(), i.quantity()))
                .toList(),
            request.requestKey());
    if (request.simulateTimeout() && !Boolean.TRUE.equals(result.get("replayed")))
      throw new OrderService.Problem("committed_response_timeout_retry_same_key", 504);
    return result;
  }

  @PostMapping("/orders/{id}/pay")
  public Object pay(
      Authentication a, @PathVariable String id, @Valid @RequestBody Payment request) {
    return service.pay(actor(a), id, request.eventId(), request.amountCents());
  }

  @PostMapping("/orders/{id}/advance")
  public Object advance(
      Authentication a, @PathVariable String id, @Valid @RequestBody Advance request) {
    return service.advance(actor(a), id, request.expectedVersion(), request.target());
  }

  @PostMapping("/orders/{id}/cancel")
  public Object cancel(
      Authentication a, @PathVariable String id, @Valid @RequestBody Cancel request) {
    return service.cancel(actor(a), id, request.expectedVersion(), request.reason());
  }

  @PostMapping("/expire")
  public Object expire(Authentication a) {
    return service.expire(actor(a));
  }

  @GetMapping("/outbox")
  public Object outbox(Authentication a) {
    return service.outbox(actor(a));
  }

  @PostMapping("/outbox/dispatch")
  public Object dispatch(Authentication a, @RequestBody Dispatch request) {
    return service.dispatch(actor(a), request.simulateAckLost());
  }

  @GetMapping("/stats")
  public Object stats(Authentication a) {
    return service.stats(actor(a));
  }

  @GetMapping(value = "/orders.csv", produces = "text/csv;charset=UTF-8")
  public ResponseEntity<String> csv(Authentication a) {
    return ResponseEntity.ok()
        .header("Content-Disposition", "attachment; filename=orders.csv")
        .body(service.csv(actor(a)));
  }

  @ExceptionHandler(OrderService.Problem.class)
  ResponseEntity<Object> problem(OrderService.Problem e) {
    return ResponseEntity.status(e.status).body(Map.of("error", e.code));
  }
}
