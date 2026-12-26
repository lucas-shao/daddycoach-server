package me.daddycoach.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.security.AuthPrincipal;
import me.daddycoach.security.RateLimiter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
  public static final String ANON_PRINCIPAL = "00000000000000000000000000";
  private final JdbcTemplate jdbc;
  private final DaddyCoachProperties props;
  private final Clock clock;
  private final RateLimiter rateLimiter;
  private final Argon2PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();

  public AuthService(JdbcTemplate jdbc, DaddyCoachProperties props, Clock clock, RateLimiter rateLimiter) {
    this.jdbc = jdbc;
    this.props = props;
    this.clock = clock;
    this.rateLimiter = rateLimiter;
  }

  public Argon2PasswordEncoder encoder() {
    return encoder;
  }

  public Map<String, Object> issueAnonymousCsrf(HttpServletResponse response) {
    String token = Hashes.randomToken(24);
    addCookie(response, props.getCsrfCookieName(), token, props.getSessionTtlDays() * 24 * 3600, false);
    return Map.of("csrfToken", token);
  }

  public void validateAnonymousCsrf(HttpServletRequest request) {
    String header = request.getHeader("X-CSRF-Token");
    String cookie = readCookie(request, props.getCsrfCookieName());
    if (header == null || cookie == null || !Hashes.constantTimeEquals(header, cookie)) {
      throw ApiException.forbidden("CSRF_INVALID", "请求校验失败，请刷新后重试");
    }
    validateOrigin(request);
  }

  public void validateOrigin(HttpServletRequest request) {
    String origin = request.getHeader("Origin");
    if (origin == null || origin.isBlank()) {
      String referer = request.getHeader("Referer");
      if (referer != null) {
        origin = referer;
      }
    }
    if (origin == null || origin.isBlank()) {
      throw ApiException.forbidden("CSRF_INVALID", "请求校验失败，请刷新后重试");
    }
    boolean ok = props.allowedOriginList().stream().anyMatch(origin::startsWith);
    if (!ok) {
      throw ApiException.forbidden("CSRF_INVALID", "请求校验失败，请刷新后重试");
    }
  }

  @Transactional
  public Map<String, Object> login(String passphrase, HttpServletRequest request, HttpServletResponse response) {
    String ip = clientIp(request);
    String lockKey = "login:" + ip;
    if (rateLimiter.isLocked(lockKey)) {
      throw new ApiException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "口令无效，请重试", null, null, 900);
    }
    validateAnonymousCsrf(request);
    Map<String, Object> family = familyRow();
    String hash = (String) family.get("passphrase_hash");
    if (passphrase == null || !encoder.matches(passphrase, hash)) {
      rateLimiter.recordFailure(lockKey, 5, 15 * 60, 15 * 60);
      throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "口令无效，请重试");
    }
    rateLimiter.clearFailures(lockKey);
    String sessionToken = Hashes.randomToken(32);
    String csrfToken = Hashes.randomToken(24);
    Instant now = clock.instant();
    Instant expires = now.plus(props.getSessionTtlDays(), ChronoUnit.DAYS);
    String sessionId = Ulids.next();
    jdbc.update(
        "INSERT INTO dad_session (id, family_id, token_digest, csrf_digest, created_at, last_seen_at, expires_at) VALUES (?,?,?,?,?,?,?)",
        sessionId, family.get("id"), Hashes.sha256Hex(sessionToken), Hashes.sha256Hex(csrfToken),
        java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), java.sql.Timestamp.from(expires));
    addCookie(response, props.getCookieName(), sessionToken, props.getSessionTtlDays() * 24 * 3600, true);
    addCookie(response, props.getCsrfCookieName(), csrfToken, props.getSessionTtlDays() * 24 * 3600, false);
    return Map.of(
        "csrfToken", csrfToken,
        "serverBusinessDate", Times.businessDate(clock).toString(),
        "expiresAt", Times.format(expires)
    );
  }

  public Map<String, Object> session(AuthPrincipal principal) {
    requireDad(principal);
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT csrf_digest FROM dad_session WHERE id = ?", principal.sessionId());
    // CSRF token is not recoverable from digest; rotate a fresh token bound to session.
    String csrfToken = Hashes.randomToken(24);
    jdbc.update("UPDATE dad_session SET csrf_digest = ?, last_seen_at = now() WHERE id = ?",
        Hashes.sha256Hex(csrfToken), principal.sessionId());
    var today = Times.businessDate(clock);
    return Map.of(
        "csrfToken", csrfToken,
        "serverBusinessDate", today.toString(),
        "tomorrow", today.plusDays(1).toString()
    );
  }

  public void attachSessionCsrfCookie(HttpServletResponse response, String csrfToken) {
    addCookie(response, props.getCsrfCookieName(), csrfToken, props.getSessionTtlDays() * 24 * 3600, false);
  }

  @Transactional
  public void logout(AuthPrincipal principal, HttpServletResponse response) {
    requireDad(principal);
    jdbc.update("UPDATE dad_session SET revoked_at = now() WHERE id = ?", principal.sessionId());
    expireCookie(response, props.getCookieName(), true);
    expireCookie(response, props.getCsrfCookieName(), false);
  }

  public AuthPrincipal authenticate(HttpServletRequest request) {
    boolean touchSession = isWriteMethod(request.getMethod());
    String auth = request.getHeader("Authorization");
    if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
      return authenticateDevice(auth.substring(7).trim(), touchSession);
    }
    String session = readCookie(request, props.getCookieName());
    if (session != null && !session.isBlank()) {
      return authenticateDad(session, request, touchSession);
    }
    return new AuthPrincipal(AuthPrincipal.Kind.ANONYMOUS, familyIdOrNull(), childIdOrNull(), ANON_PRINCIPAL, null, null);
  }

  private static boolean isWriteMethod(String method) {
    return method != null
        && !"GET".equalsIgnoreCase(method)
        && !"HEAD".equalsIgnoreCase(method)
        && !"OPTIONS".equalsIgnoreCase(method);
  }

  public void validateDadCsrf(HttpServletRequest request, AuthPrincipal principal) {
    if (!principal.isDad()) {
      return;
    }
    String method = request.getMethod();
    if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method)) {
      return;
    }
    String header = request.getHeader("X-CSRF-Token");
    if (header == null || header.isBlank()) {
      throw ApiException.forbidden("CSRF_INVALID", "请求校验失败，请刷新后重试");
    }
    String digest = jdbc.queryForObject("SELECT csrf_digest FROM dad_session WHERE id = ?", String.class, principal.sessionId());
    if (digest == null || !Hashes.constantTimeEquals(digest, Hashes.sha256Hex(header))) {
      throw ApiException.forbidden("CSRF_INVALID", "请求校验失败，请刷新后重试");
    }
    validateOrigin(request);
  }

  public boolean matchesPassphrase(String passphrase) {
    Map<String, Object> family = familyRow();
    return passphrase != null && encoder.matches(passphrase, (String) family.get("passphrase_hash"));
  }

  public Map<String, Object> familyRow() {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM family ORDER BY created_at LIMIT 1");
    if (rows.isEmpty()) {
      throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "家庭尚未初始化");
    }
    return rows.getFirst();
  }

  public String familyId() {
    return (String) familyRow().get("id");
  }

  public String childId() {
    return jdbc.queryForObject("SELECT id FROM child_profile WHERE family_id = ?", String.class, familyId());
  }

  private String familyIdOrNull() {
    List<String> ids = jdbc.query("SELECT id FROM family ORDER BY created_at LIMIT 1", (rs, i) -> rs.getString(1));
    return ids.isEmpty() ? null : ids.getFirst();
  }

  private String childIdOrNull() {
    String familyId = familyIdOrNull();
    if (familyId == null) {
      return null;
    }
    List<String> ids = jdbc.query("SELECT id FROM child_profile WHERE family_id = ?", (rs, i) -> rs.getString(1), familyId);
    return ids.isEmpty() ? null : ids.getFirst();
  }

  private AuthPrincipal authenticateDevice(String token, boolean touchSession) {
    if (token == null || token.isBlank()) {
      throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "DEVICE_TOKEN_INVALID", "设备凭证无效");
    }
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM device_binding WHERE token_digest = ?", Hashes.sha256Hex(token));
    if (rows.isEmpty()) {
      throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "DEVICE_TOKEN_INVALID", "设备凭证无效");
    }
    Map<String, Object> row = rows.getFirst();
    if (row.get("revoked_at") != null) {
      throw ApiException.forbidden("DEVICE_REVOKED", "设备已撤销，请重新绑定");
    }
    if (touchSession) {
      jdbc.update("UPDATE device_binding SET last_seen_at = now() WHERE id = ?", row.get("id"));
    }
    String familyId = (String) row.get("family_id");
    String childId = jdbc.queryForObject("SELECT id FROM child_profile WHERE family_id = ?", String.class, familyId);
    return new AuthPrincipal(AuthPrincipal.Kind.DEVICE, familyId, childId, (String) row.get("id"), (String) row.get("id"), null);
  }

  private AuthPrincipal authenticateDad(String token, HttpServletRequest request, boolean touchSession) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM dad_session WHERE token_digest = ?", Hashes.sha256Hex(token));
    if (rows.isEmpty()) {
      throw ApiException.unauthenticated();
    }
    Map<String, Object> row = rows.getFirst();
    Instant expires = ((java.sql.Timestamp) row.get("expires_at")).toInstant();
    if (row.get("revoked_at") != null || expires.isBefore(clock.instant())) {
      throw ApiException.unauthenticated();
    }
    if (touchSession) {
      Instant renewed = clock.instant().plus(props.getSessionTtlDays(), ChronoUnit.DAYS);
      jdbc.update("UPDATE dad_session SET last_seen_at = now(), expires_at = ? WHERE id = ?",
          java.sql.Timestamp.from(renewed), row.get("id"));
    }
    String familyId = (String) row.get("family_id");
    String childId = jdbc.queryForObject("SELECT id FROM child_profile WHERE family_id = ?", String.class, familyId);
    return new AuthPrincipal(AuthPrincipal.Kind.DAD, familyId, childId, (String) row.get("id"), null, (String) row.get("id"));
  }

  public static void requireDad(AuthPrincipal principal) {
    if (principal == null || !principal.isDad()) {
      throw ApiException.forbidden("FORBIDDEN", "当前角色不能执行这个操作");
    }
  }

  public static void requireDevice(AuthPrincipal principal) {
    if (principal == null || !principal.isDevice()) {
      throw ApiException.forbidden("FORBIDDEN", "当前角色不能执行这个操作");
    }
  }

  public static void requireDadOrDevice(AuthPrincipal principal) {
    if (principal == null || (!principal.isDad() && !principal.isDevice())) {
      throw ApiException.unauthenticated();
    }
  }

  public static String clientIp(HttpServletRequest request) {
    String forwarded = request.getHeader("X-Forwarded-For");
    if (forwarded != null && !forwarded.isBlank()) {
      return forwarded.split(",")[0].trim();
    }
    return request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
  }

  public static String readCookie(HttpServletRequest request, String name) {
    Cookie[] cookies = request.getCookies();
    if (cookies == null) {
      return null;
    }
    for (Cookie cookie : cookies) {
      if (name.equals(cookie.getName())) {
        return cookie.getValue();
      }
    }
    return null;
  }

  private void addCookie(HttpServletResponse response, String name, String value, int maxAge, boolean httpOnly) {
    ResponseCookie cookie = ResponseCookie.from(name, value)
        .httpOnly(httpOnly)
        .secure(props.isCookieSecure())
        .sameSite("Lax")
        .path("/")
        .maxAge(maxAge)
        .build();
    response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
  }

  private void expireCookie(HttpServletResponse response, String name, boolean httpOnly) {
    ResponseCookie cookie = ResponseCookie.from(name, "")
        .httpOnly(httpOnly)
        .secure(props.isCookieSecure())
        .sameSite("Lax")
        .path("/")
        .maxAge(0)
        .build();
    response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
  }
}
