package me.daddycoach.common;

import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {
  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(ApiException.class)
  public ResponseEntity<ApiResponse<Object>> handleApi(ApiException ex, HttpServletResponse response) {
    if (ex.getRetryAfterSeconds() != null) {
      response.setHeader("Retry-After", String.valueOf(ex.getRetryAfterSeconds()));
    }
    return ResponseEntity.status(ex.getStatus())
        .body(ApiResponse.fail(ex.getCode(), ex.getMessage(), ex.getData(), RequestIds.current(), ex.getErrors()));
  }

  @ExceptionHandler({
      MethodArgumentNotValidException.class,
      MissingServletRequestParameterException.class,
      MissingServletRequestPartException.class,
      HttpMessageNotReadableException.class
  })
  public ResponseEntity<ApiResponse<Object>> handleBadRequest(Exception ex) {
    List<ApiError> errors = null;
    if (ex instanceof MethodArgumentNotValidException manv) {
      errors = manv.getBindingResult().getFieldErrors().stream()
          .map(err -> new ApiError(err.getField(), err.getDefaultMessage()))
          .toList();
      return ResponseEntity.unprocessableEntity()
          .body(ApiResponse.fail("VALIDATION_FAILED", "请检查填写内容", null, RequestIds.current(), errors));
    }
    return ResponseEntity.badRequest()
        .body(ApiResponse.fail("BAD_REQUEST", "参数格式错误", null, RequestIds.current(), null));
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  public ResponseEntity<ApiResponse<Object>> handleTooLarge() {
    return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
        .body(ApiResponse.fail("PAYLOAD_TOO_LARGE", "文件太大了，请换一个小一点的", null, RequestIds.current(), null));
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public ResponseEntity<ApiResponse<Object>> handleUnsupported() {
    return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
        .body(ApiResponse.fail("UNSUPPORTED_MEDIA_TYPE", "文件格式不支持", null, RequestIds.current(), null));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<ApiResponse<Object>> handleMissing() {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ApiResponse.fail("NOT_FOUND", "记录不存在或已删除，请刷新列表", null, RequestIds.current(), null));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ApiResponse<Object>> handleOther(Exception ex) {
    log.error("Unhandled error requestId={}", RequestIds.current(), ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(ApiResponse.fail("INTERNAL_ERROR", "服务暂时出了点问题，请稍后再试", null, RequestIds.current(), null));
  }
}
