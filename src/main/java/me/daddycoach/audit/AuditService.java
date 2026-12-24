package me.daddycoach.audit;

import java.time.Clock;
import me.daddycoach.common.Ulids;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AuditService {
  private final JdbcTemplate jdbc;
  private final Clock clock;

  public AuditService(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  public void record(AuthPrincipal principal, String action, String objectType, String objectId) {
    String actorType = principal == null ? "system" : (principal.isDevice() ? "device" : (principal.isDad() ? "dad" : "system"));
    String actorId = principal == null || principal.principalId() == null ? "00000000000000000000000000" : principal.principalId();
    String familyId = principal == null ? null : principal.familyId();
    if (familyId == null) {
      familyId = jdbc.queryForObject("SELECT id FROM family ORDER BY created_at LIMIT 1", String.class);
    }
    record(actorType, actorId, familyId, action, objectType, objectId);
  }

  public void recordSystem(String familyId, String action, String objectType, String objectId) {
    record("system", "00000000000000000000000000", familyId, action, objectType, objectId);
  }

  public void record(String actorType, String actorId, String familyId, String action, String objectType, String objectId) {
    jdbc.update(
        """
        INSERT INTO audit_log (id, occurred_at, actor_type, actor_id, family_id, action, object_type, object_id)
        VALUES (?,?,?,?,?,?,?,?)
        """,
        Ulids.next(), java.sql.Timestamp.from(clock.instant()), actorType, actorId, familyId, action, objectType, objectId);
  }
}
