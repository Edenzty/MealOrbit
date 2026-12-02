package lab.takeaway;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Versioned read-through metadata cache. Checkout always revalidates SQL facts. */
@Component
public class CatalogCache {
  private final StringRedisTemplate redis;
  private final ObjectMapper json;
  private final boolean enabled;
  private final AtomicLong hits = new AtomicLong(),
      misses = new AtomicLong(),
      failures = new AtomicLong();

  public CatalogCache(
      StringRedisTemplate redis,
      ObjectMapper json,
      @Value("${takeaway.cache.enabled:false}") boolean enabled) {
    this.redis = redis;
    this.json = json;
    this.enabled = enabled;
  }

  public Map<String, Object> get(long shop, long version, Supplier<Map<String, Object>> loader) {
    String key = "takeaway:catalog:" + shop + ":v" + version;
    if (enabled)
      try {
        String value = redis.opsForValue().get(key);
        if (value != null) {
          hits.incrementAndGet();
          var result = json.readValue(value, new TypeReference<Map<String, Object>>() {});
          result.put("cache_source", "redis");
          return result;
        }
      } catch (Exception failure) {
        failures.incrementAndGet();
      }
    misses.incrementAndGet();
    var result = loader.get();
    if (enabled)
      try {
        redis.opsForValue().set(key, json.writeValueAsString(result), Duration.ofSeconds(90));
      } catch (Exception failure) {
        failures.incrementAndGet();
      }
    result.put("cache_source", enabled ? "database" : "database_cache_disabled");
    return result;
  }

  public Map<String, Object> stats() {
    return Map.of(
        "enabled",
        enabled,
        "hits",
        hits.get(),
        "misses",
        misses.get(),
        "failures",
        failures.get(),
        "checkout_source",
        "database");
  }
}
