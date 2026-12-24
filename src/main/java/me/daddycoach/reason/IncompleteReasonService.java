package me.daddycoach.reason;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.audit.AuditService;
import me.daddycoach.auth.AuthService;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.media.MediaService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class IncompleteReasonService {
  public static final String SUCCESS_MESSAGE = "谢谢你告诉爸爸，今天辛苦啦，先休息一下吧";

  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final Jsons jsons;
  private final MediaService mediaService;
  private final CheckInService checkInService;
  private final AuditService auditService;

  public IncompleteReasonService(JdbcTemplate jdbc, Clock clock, Jsons jsons, MediaService mediaService,
                                 CheckInService checkInService, AuditService auditService) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.jsons = jsons;
    this.mediaService = mediaService;
    this.checkInService = checkInService;
    this.auditService = auditService;
  }

  public Map<String, Object> uploadVoice(AuthPrincipal principal, MultipartFile file) {
    AuthService.requireDevice(principal);
    return mediaService.upload(principal, "INCOMPLETE_REASON_VOICE", file);
  }

  @Transactional
  public Map<String, Object> submit(AuthPrincipal principal, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    LocalDate today = Times.businessDate(clock);
    LocalDate date = body.get("businessDate") == null ? today : LocalDate.parse(String.valueOf(body.get("businessDate")));
    if (!date.equals(today)) {
      throw ApiException.conflict("DATE_ROLLED_OVER", "今天已经过去了，不能再提交昨天的说明", Map.of("serverBusinessDate", today.toString()));
    }
    String voiceId = body.get("voiceMediaId") == null ? null : String.valueOf(body.get("voiceMediaId"));
    String tag = body.get("reasonTag") == null ? null : String.valueOf(body.get("reasonTag"));
    String transcript = body.get("transcript") == null ? null : String.valueOf(body.get("transcript"));
    if ((voiceId == null || voiceId.isBlank()) && (tag == null || tag.isBlank()) && (transcript == null || transcript.isBlank())) {
      throw ApiException.validation("请录音或选择一个原因", List.of());
    }
    checkInService.recompute(principal.childId(), date);
    List<String> remaining = remainingItems(principal.childId(), date);
    String targetType = String.valueOf(body.getOrDefault("targetType", "all_remaining"));
    @SuppressWarnings("unchecked")
    List<String> requested = body.get("targetItemIds") instanceof List<?> list
        ? list.stream().map(String::valueOf).toList()
        : remaining;
    if ("all_remaining".equals(targetType)) {
      requested = remaining;
    }
    if (!remaining.containsAll(requested) || requested.isEmpty()) {
      throw ApiException.conflict("SCOPE_CHANGED", "未完成的项目有变化，请刷新后再说明", Map.of("remainingItemIds", remaining));
    }
    boolean overwrite = Boolean.TRUE.equals(body.get("overwriteConfirmed"));
    List<String> overlapping = overlapping(requested);
    if (!overlapping.isEmpty() && !overwrite) {
      throw ApiException.conflict("STATE_CONFLICT", "这些项目已经有说明，确认后可以覆盖", Map.of("affectedItemIds", overlapping));
    }
    if (!overlapping.isEmpty()) {
      jdbc.update(
          """
          UPDATE incomplete_reason_item SET active = false
          WHERE plan_item_id IN (%s) AND active = true
          """.formatted(placeholders(overlapping.size())),
          overlapping.toArray());
    }
    String id = Ulids.next();
    Double duration = null;
    if (voiceId != null) {
      Map<String, Object> media = mediaService.load(voiceId);
      if (media.get("duration_ms") != null) {
        duration = ((Number) media.get("duration_ms")).intValue() / 1000.0;
      }
    }
    jdbc.update(
        """
        INSERT INTO incomplete_reason (id, child_id, business_date, target_type, target_item_ids, voice_asset_id, duration_sec, transcript, reason_tag, expires_at)
        VALUES (?,?,?,?,?::jsonb,?,?,?,?,?)
        """,
        id, principal.childId(), java.sql.Date.valueOf(date), targetType, jsons.write(requested),
        voiceId, duration, transcript, tag,
        java.sql.Timestamp.from(clock.instant().plus(30, ChronoUnit.DAYS)));
    for (String itemId : requested) {
      jdbc.update("INSERT INTO incomplete_reason_item (reason_id, plan_item_id, active) VALUES (?,?, true)", id, itemId);
    }
    Map<String, Object> checkIn = checkInService.recompute(principal.childId(), date);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("reason", Map.of("id", id, "targetType", targetType, "targetItemIds", requested, "status", "active", "version", 1));
    data.put("checkIn", checkIn);
    data.put("successMessage", SUCCESS_MESSAGE);
    return data;
  }

  @Transactional
  public Map<String, Object> patch(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = load(principal.childId(), id);
    LocalDate date = ((java.sql.Date) row.get("business_date")).toLocalDate();
    if (!date.equals(Times.businessDate(clock))) {
      throw ApiException.conflict("DATE_ROLLED_OVER", "今天已经过去了，不能再修改昨天的说明", null);
    }
    int current = ((Number) row.get("version")).intValue();
    int version = body.get("version") == null ? -1 : ((Number) body.get("version")).intValue();
    if (version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), row);
    }
    jdbc.update("UPDATE incomplete_reason SET status = 'superseded', version = version + 1, updated_at = now() WHERE id = ?", id);
    jdbc.update("UPDATE incomplete_reason_item SET active = false WHERE reason_id = ?", id);
    body.put("overwriteConfirmed", true);
    body.put("businessDate", date.toString());
    return submit(principal, body);
  }

  @Transactional
  public Map<String, Object> withdraw(AuthPrincipal principal, String id, Integer version) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = load(principal.childId(), id);
    LocalDate date = ((java.sql.Date) row.get("business_date")).toLocalDate();
    if (!date.equals(Times.businessDate(clock))) {
      throw ApiException.conflict("DATE_ROLLED_OVER", "今天已经过去了，不能再撤回昨天的说明", null);
    }
    int current = ((Number) row.get("version")).intValue();
    if (version != null && version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), row);
    }
    jdbc.update("UPDATE incomplete_reason SET status = 'withdrawn', version = version + 1, updated_at = now() WHERE id = ?", id);
    jdbc.update("UPDATE incomplete_reason_item SET active = false WHERE reason_id = ?", id);
    Map<String, Object> checkIn = checkInService.recompute(principal.childId(), date);
    return Map.of("checkIn", checkIn);
  }

  public void streamVoice(AuthPrincipal principal, String id, HttpServletRequest request, HttpServletResponse response) {
    AuthService.requireDad(principal);
    Map<String, Object> row = load(principal.childId(), id);
    if (!"active".equals(row.get("status")) || row.get("content_deleted_at") != null || row.get("voice_asset_id") == null) {
      throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
    }
    mediaService.stream((String) row.get("voice_asset_id"), null, principal, request, response);
  }

  @Transactional
  public void deleteContent(AuthPrincipal principal, String id) {
    AuthService.requireDad(principal);
    Map<String, Object> row = load(principal.childId(), id);
    if (row.get("voice_asset_id") != null) {
      Map<String, Object> media = mediaService.load((String) row.get("voice_asset_id"));
      mediaService.markDeleted((String) row.get("voice_asset_id"), media);
    }
    jdbc.update(
        """
        UPDATE incomplete_reason
        SET voice_asset_id = NULL, transcript = NULL, reason_tag = NULL,
            content_deleted_at = now(), content_deleted = true, updated_at = now()
        WHERE id = ?
        """,
        id);
    auditService.record(principal, "DELETE_REASON_CONTENT", "incomplete_reason", id);
  }

  private List<String> remainingItems(String childId, LocalDate date) {
    checkInService.ensureAssignment(childId, date);
    Map<String, Object> view = checkInService.view(childId, date);
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT planned_item_ids, completed_item_ids FROM daily_check_in WHERE child_id = ? AND business_date = ?",
        childId, java.sql.Date.valueOf(date));
    if (rows.isEmpty()) {
      return List.of();
    }
    List<String> planned = jsons.stringList(String.valueOf(rows.getFirst().get("planned_item_ids")));
    List<String> completed = jsons.stringList(String.valueOf(rows.getFirst().get("completed_item_ids")));
    return planned.stream().filter(id -> !completed.contains(id)).toList();
  }

  private List<String> overlapping(List<String> itemIds) {
    if (itemIds.isEmpty()) {
      return List.of();
    }
    return jdbc.query(
        "SELECT plan_item_id FROM incomplete_reason_item WHERE active = true AND plan_item_id IN (" + placeholders(itemIds.size()) + ")",
        (rs, i) -> rs.getString(1), itemIds.toArray());
  }

  private Map<String, Object> load(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM incomplete_reason WHERE id = ? AND child_id = ?", id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private String placeholders(int n) {
    return String.join(",", java.util.Collections.nCopies(n, "?"));
  }
}
