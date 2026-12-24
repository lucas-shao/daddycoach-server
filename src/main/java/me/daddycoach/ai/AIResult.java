package me.daddycoach.ai;

public record AIResult<T>(AIStatus status, T value, AIFailure failure, long elapsedMs) {
  public static <T> AIResult<T> ok(T value, long elapsedMs) {
    return new AIResult<>(AIStatus.OK, value, null, elapsedMs);
  }

  public static <T> AIResult<T> degraded(AIFailure failure, long elapsedMs) {
    return new AIResult<>(AIStatus.DEGRADED, null, failure, elapsedMs);
  }
}
