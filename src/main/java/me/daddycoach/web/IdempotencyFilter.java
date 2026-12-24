package me.daddycoach.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.RequestIds;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.security.AuthContext;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class IdempotencyFilter extends OncePerRequestFilter {
  private final JdbcTemplate jdbc;
  private final ObjectMapper mapper;
  private final Clock clock;
  private final DaddyCoachProperties props;

  public IdempotencyFilter(JdbcTemplate jdbc, ObjectMapper mapper, Clock clock, DaddyCoachProperties props) {
    this.jdbc = jdbc;
    this.mapper = mapper;
    this.clock = clock;
    this.props = props;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String path = request.getRequestURI();
    if (!path.startsWith("/api/v1/") || !isWrite(request.getMethod())) {
      filterChain.doFilter(request, response);
      return;
    }
    HttpServletRequest effective = request;
    byte[] body = new byte[0];
    String contentType = request.getContentType() == null ? "" : request.getContentType();
    if (!contentType.toLowerCase().startsWith("multipart/")) {
      body = request.getInputStream().readAllBytes();
      effective = new CachedBodyHttpServletRequest(request, body);
    }
    String key = firstNonBlank(request.getHeader("Idempotency-Key"), request.getHeader("X-Client-Request-Id"));
    if (key == null) {
      writeError(response, new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "写操作需要提供幂等键"));
      return;
    }
    if (key.length() > 80) {
      writeError(response, ApiException.badRequest("幂等键过长"));
      return;
    }
    AuthPrincipal principal = AuthContext.get();
    String principalType = principal != null && principal.isDevice() ? "device" : "dad";
    String principalId = principal == null || principal.principalId() == null ? AuthService.ANON_PRINCIPAL : principal.principalId();
    String hash = Hashes.sha256Hex(request.getMethod() + "\n" + path + "\n" + request.getQueryString() + "\n" + Hashes.sha256Hex(body)
        + "\n" + contentType + "\n" + request.getContentLengthLong());
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM idempotency_record WHERE principal_type = ? AND principal_id = ? AND idem_key = ? AND expires_at > now()",
        principalType, principalId, key);
    if (!existing.isEmpty()) {
      Map<String, Object> row = existing.getFirst();
      if (!hash.equals(row.get("request_hash"))) {
        writeError(response, ApiException.conflict("IDEMPOTENCY_CONFLICT", "同一请求标识携带了不同内容", null));
        return;
      }
      Object status = row.get("response_status");
      Object stored = row.get("response_body");
      if (status != null && stored != null) {
        response.setStatus(((Number) status).intValue());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(stored.toString().getBytes(StandardCharsets.UTF_8));
        return;
      }
    } else {
      Instant now = clock.instant();
      jdbc.update(
          "INSERT INTO idempotency_record (id, principal_type, principal_id, idem_key, request_hash, created_at, expires_at) VALUES (?,?,?,?,?,?,?)",
          Ulids.next(), principalType, principalId, key, hash,
          java.sql.Timestamp.from(now),
          java.sql.Timestamp.from(now.plus(props.getIdempotencyTtlHours(), ChronoUnit.HOURS)));
    }
    ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
    try {
      filterChain.doFilter(effective, wrapped);
      byte[] respBody = wrapped.getContentAsByteArray();
      jdbc.update(
          "UPDATE idempotency_record SET response_status = ?, response_body = ?::jsonb WHERE principal_type = ? AND principal_id = ? AND idem_key = ?",
          wrapped.getStatus(), new String(respBody, StandardCharsets.UTF_8), principalType, principalId, key);
      wrapped.copyBodyToResponse();
    } catch (Exception ex) {
      jdbc.update("DELETE FROM idempotency_record WHERE principal_type = ? AND principal_id = ? AND idem_key = ? AND response_status IS NULL",
          principalType, principalId, key);
      throw ex;
    }
  }

  private boolean isWrite(String method) {
    return "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method) || "DELETE".equals(method);
  }

  private String firstNonBlank(String a, String b) {
    if (a != null && !a.isBlank()) {
      return a.trim();
    }
    if (b != null && !b.isBlank()) {
      return b.trim();
    }
    return null;
  }

  private void writeError(HttpServletResponse response, ApiException ex) throws IOException {
    response.setStatus(ex.getStatus().value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    mapper.writeValue(response.getOutputStream(),
        ApiResponse.fail(ex.getCode(), ex.getMessage(), ex.getData(), RequestIds.current(), ex.getErrors()));
  }
}
