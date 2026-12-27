package me.daddycoach.device;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.security.AuthPrincipal;
import me.daddycoach.security.RateLimiter;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeviceService {
  private final JdbcTemplate jdbc;
  private final AuthService authService;
  private final DaddyCoachProperties props;
  private final Clock clock;
  private final RateLimiter rateLimiter;
  private final SecureRandom random = new SecureRandom();

  public DeviceService(JdbcTemplate jdbc, AuthService authService, DaddyCoachProperties props, Clock clock, RateLimiter rateLimiter) {
    this.jdbc = jdbc;
    this.authService = authService;
    this.props = props;
    this.clock = clock;
    this.rateLimiter = rateLimiter;
  }

  @Transactional
  public Map<String, Object> createPairingCode(AuthPrincipal principal) {
    AuthService.requireDad(principal);
    String code = String.format("%06d", random.nextInt(1_000_000));
    Instant expires = clock.instant().plus(props.getPairingTtlMinutes(), ChronoUnit.MINUTES);
    jdbc.update(
        "INSERT INTO pairing_code (id, family_id, code_digest, expires_at) VALUES (?,?,?,?)",
        Ulids.next(), principal.familyId(), Hashes.sha256Hex(code), java.sql.Timestamp.from(expires));
    return Map.of("pairingCode", code, "expiresAt", Times.format(expires));
  }

  @Transactional
  public Map<String, Object> bind(String pairingCode, String deviceId, String deviceName, String ip) {
    rateLimiter.check("bind:" + ip, 10, 15 * 60);
    if (pairingCode == null || deviceId == null || deviceId.isBlank()) {
      throw ApiException.badRequest("参数格式错误");
    }
    List<Map<String, Object>> codes = jdbc.queryForList(
        "SELECT * FROM pairing_code WHERE code_digest = ?", Hashes.sha256Hex(pairingCode));
    if (codes.isEmpty()) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "配对码无效或已过期");
    }
    Map<String, Object> code = codes.getFirst();
    Instant expires = ((java.sql.Timestamp) code.get("expires_at")).toInstant();
    if (code.get("consumed_at") != null || expires.isBefore(clock.instant())) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "配对码无效或已过期");
    }
    String familyId = (String) code.get("family_id");
    Integer active = jdbc.queryForObject(
        "SELECT COUNT(*) FROM device_binding WHERE family_id = ? AND revoked_at IS NULL", Integer.class, familyId);
    if (active != null && active > 0) {
      throw ApiException.conflict("DEVICE_ALREADY_BOUND", "已经有一台有效学习设备，请先撤销旧设备", null);
    }
    String token = Hashes.randomToken(32);
    String bindingId = Ulids.next();
    jdbc.update(
        "INSERT INTO device_binding (id, family_id, device_id, token_digest, device_name, bound_at, last_seen_at) VALUES (?,?,?,?,?, now(), now())",
        bindingId, familyId, deviceId, Hashes.sha256Hex(token), deviceName);
    jdbc.update("UPDATE pairing_code SET consumed_at = now() WHERE id = ?", code.get("id"));
    String childId = jdbc.queryForObject("SELECT id FROM child_profile WHERE family_id = ?", String.class, familyId);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("deviceToken", token);
    data.put("deviceBindingId", bindingId);
    data.put("familyId", familyId);
    data.put("childId", childId);
    return data;
  }

  public Map<String, Object> list(AuthPrincipal principal) {
    AuthService.requireDad(principal);
    List<Map<String, Object>> items = jdbc.query(
        "SELECT id, device_name, bound_at, last_seen_at, revoked_at FROM device_binding WHERE family_id = ? AND revoked_at IS NULL ORDER BY bound_at DESC",
        (rs, i) -> {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("id", rs.getString("id"));
          m.put("deviceName", rs.getString("device_name"));
          m.put("boundAt", Times.format(rs.getTimestamp("bound_at").toInstant()));
          m.put("lastSeenAt", rs.getTimestamp("last_seen_at") == null ? null : Times.format(rs.getTimestamp("last_seen_at").toInstant()));
          m.put("revokedAt", rs.getTimestamp("revoked_at") == null ? null : Times.format(rs.getTimestamp("revoked_at").toInstant()));
          return m;
        },
        principal.familyId());
    return Map.of("items", items);
  }

  @Transactional
  public void revoke(AuthPrincipal principal, String id) {
    AuthService.requireDad(principal);
    int updated = jdbc.update(
        "UPDATE device_binding SET revoked_at = now() WHERE id = ? AND family_id = ? AND revoked_at IS NULL",
        id, principal.familyId());
    if (updated == 0) {
      throw ApiException.notFound();
    }
  }
}
