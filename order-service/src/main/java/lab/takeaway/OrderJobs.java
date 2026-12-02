package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "takeaway.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class OrderJobs {
  final CommerceData d;
  final CatalogService catalog;
  final AtomicLong runs = new AtomicLong(),
      expired = new AtomicLong(),
      completed = new AtomicLong();
  volatile String lastError = "";

  public OrderJobs(CommerceData d, CatalogService catalog) {
    this.d = d;
    this.catalog = catalog;
  }

  @Scheduled(
      initialDelayString = "${takeaway.jobs.initial-delay-ms:10000}",
      fixedDelayString = "${takeaway.jobs.delay-ms:30000}")
  public void tick() {
    runs.incrementAndGet();
    try {
      for (var shop : catalog.shops()) {
        var actor = new OrderService.Actor("_scheduler", number(shop.get("id")), true);
        var closed = d.orders.expire(actor);
        expired.addAndGet(number(closed.get("cancelled")));
        for (var row :
            d.rows(
                "SELECT id,version FROM orders WHERE shop_id=? AND status='DELIVERING' AND"
                    + " updated_at<=? ORDER BY updated_at LIMIT 100",
                actor.shop(),
                d.orders.now().minusHours(2)))
          try {
            d.orders.advance(actor, text(row.get("id")), integer(row.get("version")), "COMPLETED");
            completed.incrementAndGet();
          } catch (OrderService.Problem race) {
            if (!race.code.equals("order_version_conflict")
                && !race.code.equals("invalid_transition")) throw race;
          }
      }
      lastError = "";
    } catch (Exception failure) {
      lastError =
          failure instanceof OrderService.Problem p ? p.code : failure.getClass().getSimpleName();
    }
  }

  public Map<String, Object> status() {
    return Map.of(
        "enabled",
        true,
        "runs",
        runs.get(),
        "expired",
        expired.get(),
        "auto_completed",
        completed.get(),
        "last_error",
        lastError,
        "delivery_completion_rule",
        "local_demo_after_2_hours");
  }
}
