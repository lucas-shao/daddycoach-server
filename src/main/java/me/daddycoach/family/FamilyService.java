package me.daddycoach.family;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiError;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Graphemes;
import me.daddycoach.common.Hashes;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.plan.PlanService;
import me.daddycoach.security.AuthPrincipal;
import me.daddycoach.security.RateLimiter;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FamilyService {
  private final JdbcTemplate jdbc;
  private final AuthService authService;
  private final Jsons jsons;
  private final Clock clock;
  private final DaddyCoachProperties props;
  private final RateLimiter rateLimiter;
  private final PlanService planService;

  public FamilyService(JdbcTemplate jdbc, AuthService authService, Jsons jsons, Clock clock,
                       DaddyCoachProperties props, RateLimiter rateLimiter, PlanService planService) {
    this.jdbc = jdbc;
    this.authService = authService;
    this.jsons = jsons;
    this.clock = clock;
    this.props = props;
    this.rateLimiter = rateLimiter;
    this.planService = planService;
  }

  public Map<String, Object> bootstrap(AuthPrincipal principal) {
    AuthService.requireDevice(principal);
    return snapshot(principal.familyId(), principal.childId(), true);
  }

  public Map<String, Object> dadSettings(AuthPrincipal principal) {
    AuthService.requireDad(principal);
    Map<String, Object> family = jdbc.queryForMap("SELECT * FROM family WHERE id = ?", principal.familyId());
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("settingsVersion", family.get("settings_version"));
    data.put("privacyConfirmedAt", ts(family.get("privacy_confirmed_at")));
    data.put("dadAvatar", avatar(family));
    data.put("dadPhotos", photos(principal.familyId(), false));
    data.put("features", features());
    return data;
  }

  @Transactional
  public Map<String, Object> parentVerification(AuthPrincipal principal, String passphrase) {
    AuthService.requireDevice(principal);
    rateLimiter.check("pv:" + principal.deviceBindingId(), 5, 15 * 60);
    if (!authService.matchesPassphrase(passphrase)) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "口令无效，请重试");
    }
    String token = Hashes.randomToken(24);
    Instant expires = clock.instant().plus(props.getParentVerificationTtlMinutes(), ChronoUnit.MINUTES);
    jdbc.update(
        "INSERT INTO parent_verification (id, family_id, device_id, token_digest, expires_at) VALUES (?,?,?,?,?)",
        Ulids.next(), principal.familyId(), principal.deviceBindingId(), Hashes.sha256Hex(token),
        java.sql.Timestamp.from(expires));
    return Map.of("parentVerificationToken", token, "expiresAt", Times.format(expires));
  }

  @Transactional
  public Map<String, Object> patchSettings(AuthPrincipal principal, String verificationToken, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    requireParentVerification(principal, verificationToken);
    Map<String, Object> family = jdbc.queryForMap("SELECT * FROM family WHERE id = ?", principal.familyId());
    int current = ((Number) family.get("settings_version")).intValue();
    int version = body.get("version") == null ? -1 : ((Number) body.get("version")).intValue();
    if (version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), snapshot(principal.familyId(), principal.childId(), true));
    }
    if (body.get("nickname") != null) {
      String nickname = String.valueOf(body.get("nickname")).trim();
      int n = Graphemes.count(nickname);
      if (n < 1 || n > 12) {
        throw ApiException.validation("昵称长度需为 1–12 个字", List.of(new ApiError("nickname", "1-12 graphemes")));
      }
      jdbc.update("UPDATE child_profile SET nickname = ?, updated_at = now() WHERE id = ?", nickname, principal.childId());
    }
    String avatarId = body.containsKey("dadAvatarId") ? (body.get("dadAvatarId") == null ? null : String.valueOf(body.get("dadAvatarId"))) : (String) family.get("dad_avatar_id");
    if (avatarId != null) {
      assertPhoto(principal.familyId(), avatarId);
    }
    List<String> photoIds = body.get("dadPhotoIds") instanceof List<?> list
        ? list.stream().map(String::valueOf).toList()
        : jsons.stringList(family.get("dad_photo_ids"));
    for (String id : photoIds) {
      assertPhoto(principal.familyId(), id);
    }
    Object clips = body.get("encouragementClipIdsByScene");
    String clipsJson = clips == null ? jsons.jsonText(family.get("encouragement_clip_ids_by_scene")) : jsons.write(clips);
    if (clips instanceof Map<?, ?> map) {
      for (Object value : map.values()) {
        if (value instanceof List<?> ids) {
          for (Object id : ids) {
            assertClip(principal.familyId(), String.valueOf(id));
          }
        }
      }
    }
    jdbc.update(
        """
        UPDATE family SET dad_avatar_id = ?, dad_photo_ids = ?::jsonb, encouragement_clip_ids_by_scene = ?::jsonb,
          settings_version = settings_version + 1, updated_at = now()
        WHERE id = ?
        """,
        avatarId, jsons.write(photoIds), clipsJson, principal.familyId());
    return snapshot(principal.familyId(), principal.childId(), true);
  }

  @Transactional
  public Map<String, Object> confirmPrivacy(AuthPrincipal principal, boolean confirmed) {
    AuthService.requireDad(principal);
    if (!confirmed) {
      throw ApiException.validation("需要确认隐私说明", List.of(new ApiError("confirmed", "must be true")));
    }
    jdbc.update(
        "UPDATE family SET privacy_confirmed_at = COALESCE(privacy_confirmed_at, now()), privacy_confirmed_by = 'dad', updated_at = now() WHERE id = ?",
        principal.familyId());
    Object ts = jdbc.queryForObject("SELECT privacy_confirmed_at FROM family WHERE id = ?", Object.class, principal.familyId());
    return Map.of("privacyConfirmedAt", ts(ts));
  }

  public Map<String, Object> reminders(AuthPrincipal principal) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM reminder_setting WHERE child_id = ?", principal.childId());
    return reminderView(row);
  }

  @Transactional
  public Map<String, Object> updateReminders(AuthPrincipal principal, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> row = jdbc.queryForMap("SELECT * FROM reminder_setting WHERE child_id = ?", principal.childId());
    int current = ((Number) row.get("version")).intValue();
    int version = body.get("version") == null ? -1 : ((Number) body.get("version")).intValue();
    if (version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), reminderView(row));
    }
    boolean enabled = body.get("enabled") == null ? (Boolean) row.get("enabled") : Boolean.TRUE.equals(body.get("enabled"));
    boolean second = body.get("secondEnabled") == null ? (Boolean) row.get("second_enabled") : Boolean.TRUE.equals(body.get("secondEnabled"));
    String first = body.get("firstTime") == null ? row.get("first_time").toString().substring(0, 5) : String.valueOf(body.get("firstTime"));
    String secondTime = body.get("secondTime") == null ? row.get("second_time").toString().substring(0, 5) : String.valueOf(body.get("secondTime"));
    if (second && !LocalTime.parse(secondTime).isAfter(LocalTime.parse(first))) {
      throw ApiException.validation("二次提醒必须晚于首次提醒", List.of(new ApiError("secondTime", "must be after firstTime")));
    }
    jdbc.update(
        "UPDATE reminder_setting SET enabled=?, first_time=?::time, second_enabled=?, second_time=?::time, version=version+1, updated_at=now() WHERE child_id=?",
        enabled, first, second, secondTime, principal.childId());
    return reminders(principal);
  }

  public Map<String, Object> snapshot(String familyId, String childId, boolean includeChild) {
    Map<String, Object> family = jdbc.queryForMap("SELECT * FROM family WHERE id = ?", familyId);
    Map<String, Object> child = jdbc.queryForMap("SELECT * FROM child_profile WHERE id = ?", childId);
    Integer typeVersion = jdbc.queryForObject("SELECT COALESCE(MAX(version),1) FROM activity_type WHERE family_id = ?", Integer.class, familyId);
    Integer photoVersion = jdbc.queryForObject("SELECT COALESCE(MAX(version),1) FROM dad_photo_asset WHERE family_id = ?", Integer.class, familyId);
    Integer clipVersion = jdbc.queryForObject("SELECT COALESCE(MAX(version),1) FROM dad_voice_clip WHERE family_id = ?", Integer.class, familyId);
    int assetsVersion = Math.max(photoVersion == null ? 1 : photoVersion, clipVersion == null ? 1 : clipVersion);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("serverBusinessDate", Times.businessDate(clock).toString());
    Map<String, Object> familyView = new LinkedHashMap<>();
    familyView.put("name", family.get("name"));
    familyView.put("timezone", family.get("timezone"));
    familyView.put("privacyConfirmedAt", ts(family.get("privacy_confirmed_at")));
    familyView.put("settingsVersion", family.get("settings_version"));
    data.put("family", familyView);
    if (includeChild) {
      Map<String, Object> childView = new LinkedHashMap<>();
      childView.put("id", child.get("id"));
      childView.put("nickname", child.get("nickname"));
      childView.put("grade", child.get("grade"));
      childView.put("englishAccent", child.get("english_accent"));
      childView.put("mathScope", child.get("math_scope"));
      data.put("child", childView);
    }
    data.put("dadAvatar", avatar(family));
    data.put("dadPhotos", photos(familyId, true));
    data.put("encouragementClipsByScene", jsons.map(family.get("encouragement_clip_ids_by_scene")));
    data.put("activityTypesVersion", typeVersion);
    data.put("activityTypes", planService.activeActivityTypes(familyId));
    data.put("assetsVersion", assetsVersion);
    data.put("features", features());
    return data;
  }

  private void requireParentVerification(AuthPrincipal principal, String token) {
    if (token == null || token.isBlank()) {
      throw ApiException.forbidden("PARENT_VERIFICATION_REQUIRED", "请先完成家长验证");
    }
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM parent_verification WHERE token_digest = ? AND device_id = ?",
        Hashes.sha256Hex(token), principal.deviceBindingId());
    if (rows.isEmpty()) {
      throw ApiException.forbidden("PARENT_VERIFICATION_REQUIRED", "请先完成家长验证");
    }
    Instant expires = ((java.sql.Timestamp) rows.getFirst().get("expires_at")).toInstant();
    if (expires.isBefore(clock.instant())) {
      throw ApiException.forbidden("PARENT_VERIFICATION_REQUIRED", "请先完成家长验证");
    }
  }

  private void assertPhoto(String familyId, String id) {
    Integer n = jdbc.queryForObject(
        "SELECT COUNT(*) FROM dad_photo_asset WHERE id = ? AND family_id = ? AND is_active = true",
        Integer.class, id, familyId);
    if (n == null || n == 0) {
      throw ApiException.validation("素材不可用", List.of(new ApiError("dadPhotoIds", "inactive or missing")));
    }
  }

  private void assertClip(String familyId, String id) {
    Integer n = jdbc.queryForObject(
        "SELECT COUNT(*) FROM dad_voice_clip WHERE id = ? AND family_id = ? AND is_active = true",
        Integer.class, id, familyId);
    if (n == null || n == 0) {
      throw ApiException.validation("素材不可用", List.of(new ApiError("encouragementClipIdsByScene", "inactive or missing")));
    }
  }

  private Map<String, Object> avatar(Map<String, Object> family) {
    Object avatarId = family.get("dad_avatar_id");
    if (avatarId == null) {
      return null;
    }
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM dad_photo_asset WHERE id = ?", avatarId);
    if (rows.isEmpty()) {
      return null;
    }
    Map<String, Object> row = rows.getFirst();
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("id", row.get("id"));
    view.put("mediaId", row.get("media_id"));
    view.put("version", row.get("version"));
    return view;
  }

  private List<Map<String, Object>> photos(String familyId, boolean celebrationOnly) {
    String sql = celebrationOnly
        ? "SELECT * FROM dad_photo_asset WHERE family_id = ? AND is_active = true AND scene = 'pb_celebration' ORDER BY display_order"
        : "SELECT * FROM dad_photo_asset WHERE family_id = ? AND is_active = true ORDER BY display_order";
    List<Map<String, Object>> out = new ArrayList<>();
    for (Map<String, Object> row : jdbc.queryForList(sql, familyId)) {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("id", row.get("id"));
      view.put("mediaId", row.get("media_id"));
      view.put("scene", row.get("scene"));
      view.put("expression", row.get("expression"));
      view.put("displayOrder", row.get("display_order"));
      out.add(view);
    }
    return out;
  }

  private Map<String, Object> features() {
    boolean whisper = props.isWhisperDeployed();
    return Map.of("whisperDeployed", whisper, "dadNoteTranscriptionAvailable", whisper);
  }

  private Map<String, Object> reminderView(Map<String, Object> row) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("enabled", row.get("enabled"));
    data.put("firstTime", row.get("first_time").toString().substring(0, 5));
    data.put("secondEnabled", row.get("second_enabled"));
    data.put("secondTime", row.get("second_time").toString().substring(0, 5));
    data.put("timezone", row.get("timezone"));
    data.put("version", row.get("version"));
    return data;
  }

  private String ts(Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof java.sql.Timestamp t) {
      return Times.format(t.toInstant());
    }
    return String.valueOf(value);
  }
}
