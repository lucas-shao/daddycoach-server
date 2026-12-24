package me.daddycoach.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
    String code,
    String message,
    T data,
    String requestId,
    List<ApiError> errors
) {
  public static <T> ApiResponse<T> ok(T data, String requestId) {
    return new ApiResponse<>("OK", "ok", data, requestId, null);
  }

  public static <T> ApiResponse<T> fail(String code, String message, T data, String requestId, List<ApiError> errors) {
    return new ApiResponse<>(code, message, data, requestId, errors);
  }
}
