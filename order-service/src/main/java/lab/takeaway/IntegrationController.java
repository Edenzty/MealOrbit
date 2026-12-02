package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class IntegrationController {
  final SandboxPayments payments;
  final ObjectProvider<BrokerOutbox> messaging;

  public IntegrationController(SandboxPayments payments, ObjectProvider<BrokerOutbox> messaging) {
    this.payments = payments;
    this.messaging = messaging;
  }

  record Refund(
      @Min(1) int expectedVersion, @NotBlank @Size(max = 200) String reason, boolean queryOnly) {}

  @GetMapping("/public/integrations")
  public Object info() {
    return Map.of(
        "integration_revision",
        "external-v1",
        "payment",
        payments.info(),
        "messaging",
        messaging.getIfAvailable() == null ? "local_simulation" : "rabbitmq");
  }

  @PostMapping("/customer/orders/{id}/sandbox-payment")
  public Object pay(Authentication auth, @PathVariable String id) {
    return payments.start(customer(auth), id);
  }

  @PostMapping("/customer/orders/{id}/sandbox-payment/query")
  public Object query(Authentication auth, @PathVariable String id) {
    return payments.query(customer(auth), id);
  }

  @PostMapping("/customer/orders/{id}/sandbox-payment/page")
  public Object page(Authentication auth, @PathVariable String id) {
    long amount = payments.reserve(customer(auth), id);
    return Map.of("order_id", id, "sandbox_page_url", payments.gateway.pageUrl(id, amount));
  }

  @GetMapping("/customer/orders/{id}/sandbox-payment/qr")
  public org.springframework.http.ResponseEntity<String> qr(
      Authentication auth, @PathVariable String id) {
    payments.owned(customer(auth), id, false);
    String qr =
        (String)
            payments
                .d
                .one("SELECT qr_code FROM sandbox_payments WHERE order_id=?", id)
                .get("qr_code");
    if (qr == null) throw new OrderService.Problem("sandbox_qr_not_available", 409);
    return org.springframework.http.ResponseEntity.ok()
        .contentType(org.springframework.http.MediaType.valueOf("image/svg+xml"))
        .body(PaymentQr.svg(qr));
  }

  @PostMapping("/merchant/orders/{id}/sandbox-refund")
  public Object refund(
      Authentication auth, @PathVariable String id, @Valid @RequestBody Refund request) {
    return payments.refund(
        writer(auth), id, request.expectedVersion(), request.reason(), request.queryOnly());
  }

  @GetMapping("/merchant/integrations/messaging")
  public Object messages(Authentication auth) {
    var user = account(auth);
    var bridge = messaging.getIfAvailable();
    return bridge == null ? Map.of("mode", "local_simulation") : bridge.status(user.shopId());
  }
}
