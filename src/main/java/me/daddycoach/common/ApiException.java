package me.daddycoach.common;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {
  private final HttpStatus status;
  private final String code;
  private final Object data;
  private final List<ApiError> errors;
  private final Integer retryAfterSeconds;

  public ApiException(HttpStatus status, String code, String message) {
    this(status, code, message, null, null, null);
  }

  public ApiException(HttpStatus status, String code, String message, Object data) {
    this(status, code, message, data, null, null);
  }

  public ApiException(HttpStatus status, String code, String message, Object data, List<ApiError> errors, Integer retryAfterSeconds) {
    super(message);
    this.status = status;
    this.code = code;
    this.data = data;
    this.errors = errors;
    this.retryAfterSeconds = retryAfterSeconds;
  }

  public static ApiException badRequest(String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", message);
  }

  public static ApiException validation(String message, List<ApiError> errors) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", message, null, errors, null);
  }

  public static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "记录不存在或已删除，请刷新列表");
  }

  public static ApiException featureDisabled() {
    return new ApiException(HttpStatus.NOT_FOUND, "FEATURE_DISABLED", "该功能暂未开放");
  }

  public static ApiException unauthenticated() {
    return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "请重新登录");
  }

  public static ApiException forbidden(String code, String message) {
    return new ApiException(HttpStatus.FORBIDDEN, code, message);
  }

  public static ApiException conflict(String code, String message, Object data) {
    return new ApiException(HttpStatus.CONFLICT, code, message, data);
  }

  public static ApiException versionConflict(int currentVersion, String serverBusinessDate, Object current) {
    return conflict("VERSION_CONFLICT", "内容已更新，请刷新后重试", Map.of(
        "currentVersion", currentVersion,
        "serverBusinessDate", serverBusinessDate,
        "current", current == null ? Map.of() : current
    ));
  }

  public HttpStatus getStatus() { return status; }
  public String getCode() { return code; }
  public Object getData() { return data; }
  public List<ApiError> getErrors() { return errors; }
  public Integer getRetryAfterSeconds() { return retryAfterSeconds; }
}
