package me.daddycoach.security;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import me.daddycoach.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class RateLimiter {
  private final Clock clock;
  private final Map<String, Window> windows = new ConcurrentHashMap<>();
  private final Map<String, Instant> locks = new ConcurrentHashMap<>();

  public RateLimiter(Clock clock) {
    this.clock = clock;
  }

  public void check(String key, int limit, int windowSeconds) {
    Instant now = clock.instant();
    Instant lockedUntil = locks.get(key);
    if (lockedUntil != null && lockedUntil.isAfter(now)) {
      throw rateLimited((int) Math.max(1, lockedUntil.getEpochSecond() - now.getEpochSecond()));
    }
    Window window = windows.compute(key, (k, existing) -> {
      if (existing == null || existing.resetAt.isBefore(now)) {
        return new Window(1, now.plusSeconds(windowSeconds));
      }
      existing.count++;
      return existing;
    });
    if (window.count > limit) {
      throw rateLimited((int) Math.max(1, window.resetAt.getEpochSecond() - now.getEpochSecond()));
    }
  }

  public void recordFailure(String key, int maxFailures, int windowSeconds, int lockSeconds) {
    Instant now = clock.instant();
    Window window = windows.compute(key, (k, existing) -> {
      if (existing == null || existing.resetAt.isBefore(now)) {
        return new Window(1, now.plusSeconds(windowSeconds));
      }
      existing.count++;
      return existing;
    });
    if (window.count >= maxFailures) {
      locks.put(key, now.plusSeconds(lockSeconds));
    }
  }

  public void clearFailures(String key) {
    windows.remove(key);
    locks.remove(key);
  }

  public boolean isLocked(String key) {
    Instant lockedUntil = locks.get(key);
    return lockedUntil != null && lockedUntil.isAfter(clock.instant());
  }

  private ApiException rateLimited(int retryAfter) {
    return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "请求过于频繁，请稍后再试", null, null, retryAfter);
  }

  private static final class Window {
    int count;
    final Instant resetAt;
    Window(int count, Instant resetAt) {
      this.count = count;
      this.resetAt = resetAt;
    }
  }
}
