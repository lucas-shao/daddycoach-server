package me.daddycoach.note;

import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Graphemes;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.media.MediaService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class DadNoteService {
  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final MediaService mediaService;
  private final DaddyCoachProperties props;

  public DadNoteService(JdbcTemplate jdbc, Clock clock, MediaService mediaService, DaddyCoachProperties props) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.mediaService = mediaService;
    this.props = props;
  }

  public Map<String, Object> uploadAudio(AuthPrincipal principal, LocalDate date, MultipartFile file) {
    AuthService.requireDad(principal);
    requireTodayOrTomorrow(date);
    Map<String, Object> uploaded = mediaService.upload(principal, "DAD_NOTE_AUDIO", file);
    uploaded.put("audioKey", uploaded.get("mediaId"));
    return uploaded;
  }

  public Map<String, Object> get(AuthPrincipal principal, LocalDate date) {
    AuthService.requireDadOrDevice(principal);
    Map<String, Object> note = principal.isDevice() ? deviceVisibleNote(principal, date) : dadVisibleNote(principal, date);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("note", note);
    data.put("serverBusinessDate", Times.businessDate(clock).toString());
    return data;
  }

  @Transactional
  public Map<String, Object> put(AuthPrincipal principal, LocalDate date, Map<String, Object> body) {
    AuthService.requireDad(principal);
    LocalDate todayDate = Times.businessDate(clock);
    requireWritablePutDate(date, todayDate);
    String content = body.get("content") == null ? null : String.valueOf(body.get("content")).trim();
    if (content != null && content.isEmpty()) {
      content = null;
    }
    String audioKey = body.get("audioKey") == null ? (body.get("mediaId") == null ? null : String.valueOf(body.get("mediaId"))) : String.valueOf(body.get("audioKey"));
    boolean keepAudio = Boolean.TRUE.equals(body.get("keepAudio"));
    boolean historical = date.isBefore(todayDate);
    if (historical && audioKey != null && !audioKey.isBlank()) {
      throw ApiException.conflict("DATE_ROLLED_OVER", "历史日期只能保存纯文字留言", Map.of("serverBusinessDate", todayDate.toString()));
    }
    if (content == null && (audioKey == null || audioKey.isBlank())) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "NOTE_EMPTY", "留言文字和录音不能都为空");
    }
    if (content != null && Graphemes.count(content) > 120) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "NOTE_TOO_LONG", "留言文字不能超过 120 字");
    }
    List<Map<String, Object>> existing = jdbc.queryForList(
        """
        SELECT * FROM dad_note
        WHERE child_id = ? AND target_date = ? AND revoked_at IS NULL
        ORDER BY updated_at DESC, created_at DESC, id DESC
        """,
        principal.childId(), java.sql.Date.valueOf(date));
    Map<String, Object> existingRow = existing.isEmpty() ? null : existing.getFirst();
    boolean retainExistingAudio = keepAudio
        && (audioKey == null || audioKey.isBlank())
        && existingRow != null
        && existingRow.get("audio_media_id") != null;
    Double duration = null;
    boolean transcribe = props.isWhisperDeployed() && Boolean.TRUE.equals(body.get("transcribe"));
    String transcriptStatus = transcribe ? "pending" : "none";
    if (retainExistingAudio) {
      audioKey = String.valueOf(existingRow.get("audio_media_id"));
      if (existingRow.get("duration_sec") instanceof Number n) {
        duration = n.doubleValue();
      }
      transcribe = Boolean.TRUE.equals(existingRow.get("transcribe"));
      transcriptStatus = existingRow.get("transcript_status") == null ? "none" : String.valueOf(existingRow.get("transcript_status"));
    } else if (audioKey != null && !audioKey.isBlank()) {
      Map<String, Object> media = mediaService.load(audioKey);
      if (!principal.familyId().equals(media.get("family_id"))
          || !"DAD_NOTE_AUDIO".equals(media.get("purpose"))
          || !"ready".equals(media.get("status"))) {
        throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
      }
      if (media.get("duration_ms") != null) {
        duration = ((Number) media.get("duration_ms")).intValue() / 1000.0;
      }
    } else {
      audioKey = null;
    }
    String contentType = content != null && audioKey != null ? "TEXT_VOICE" : (audioKey != null ? "VOICE" : "TEXT");
    int version = body.get("version") == null ? 0 : ((Number) body.get("version")).intValue();
    boolean today = date.equals(todayDate);
    if (existing.isEmpty()) {
      if (version != 0) {
        throw ApiException.versionConflict(0, Times.businessDate(clock).toString(), null);
      }
      String id = Ulids.next();
      jdbc.update(
          """
          INSERT INTO dad_note (id, child_id, target_date, content_type, content, audio_media_id, duration_sec, transcribe, transcript_status, audio_expires_at)
          VALUES (?,?,?,?,?,?,?,?,?,?)
          """,
          id, principal.childId(), java.sql.Date.valueOf(date), contentType, content, audioKey, duration, transcribe,
          transcriptStatus,
          java.sql.Timestamp.from(Times.startOfDay(date.plusDays(30))));
    } else {
      Map<String, Object> row = existingRow;
      int current = ((Number) row.get("version")).intValue();
      boolean replaceToday = today && version == 0;
      if (version != current && !replaceToday) {
        throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), view(row, true));
      }
      if (retainExistingAudio) {
        jdbc.update(
            """
            UPDATE dad_note SET content_type=?, content=?, version=version+1, updated_at=now(), published_at=now(),
              read_at=NULL, played_at=NULL
            WHERE id=?
            """,
            contentType, content, row.get("id"));
      } else {
        jdbc.update(
            """
            UPDATE dad_note SET content_type=?, content=?, audio_media_id=?, duration_sec=?, transcribe=?, transcript=NULL,
              transcript_status=?, version=version+1, updated_at=now(), published_at=now(),
              read_at=NULL, played_at=NULL, audio_expires_at=?
            WHERE id=?
            """,
            contentType, content, audioKey, duration, transcribe, transcriptStatus,
            java.sql.Timestamp.from(Times.startOfDay(date.plusDays(30))), row.get("id"));
      }
    }
    return get(principal, date);
  }

  @Transactional
  public void delete(AuthPrincipal principal, LocalDate date, Integer version) {
    AuthService.requireDad(principal);
    requireTodayOrTomorrow(date);
    List<Map<String, Object>> existing = jdbc.queryForList(
        "SELECT * FROM dad_note WHERE child_id = ? AND target_date = ? AND revoked_at IS NULL",
        principal.childId(), java.sql.Date.valueOf(date));
    if (existing.isEmpty()) {
      throw ApiException.notFound();
    }
    Map<String, Object> row = existing.getFirst();
    int current = ((Number) row.get("version")).intValue();
    if (version == null || version != current) {
      throw ApiException.versionConflict(current, Times.businessDate(clock).toString(), view(row, true));
    }
    jdbc.update("UPDATE dad_note SET revoked_at = now(), version = version + 1, updated_at = now() WHERE id = ?", row.get("id"));
    if (row.get("audio_media_id") != null) {
      Map<String, Object> media = mediaService.load((String) row.get("audio_media_id"));
      mediaService.markDeleted((String) row.get("audio_media_id"), media);
    }
  }

  @Transactional
  public Map<String, Object> markRead(AuthPrincipal principal, String id) {
    AuthService.requireDevice(principal);
    jdbc.update("UPDATE dad_note SET read_at = COALESCE(read_at, now()), updated_at = now() WHERE id = ? AND child_id = ?",
        id, principal.childId());
    return Map.of("id", id, "read", true);
  }

  @Transactional
  public Map<String, Object> markPlayed(AuthPrincipal principal, String id) {
    AuthService.requireDevice(principal);
    jdbc.update(
        "UPDATE dad_note SET played_at = COALESCE(played_at, now()), read_at = COALESCE(read_at, now()), updated_at = now() WHERE id = ? AND child_id = ?",
        id, principal.childId());
    return Map.of("id", id, "played", true);
  }

  public Map<String, Object> deviceVisibleNote(AuthPrincipal principal, LocalDate date) {
    if (date.isAfter(Times.businessDate(clock))) {
      return null;
    }
    return loadActive(principal.childId(), date, false);
  }

  public Map<String, Object> latestDeviceVisibleTextNote(AuthPrincipal principal) {
    LocalDate today = Times.businessDate(clock);
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT * FROM dad_note
        WHERE child_id = ? AND revoked_at IS NULL
          AND target_date <= ?
          AND content IS NOT NULL AND btrim(content) <> ''
        ORDER BY published_at DESC, created_at DESC, id DESC
        LIMIT 1
        """,
        principal.childId(), java.sql.Date.valueOf(today));
    if (rows.isEmpty()) {
      return null;
    }
    return view(rows.getFirst(), false);
  }

  public Map<String, Object> dadVisibleNote(AuthPrincipal principal, LocalDate date) {
    return loadActive(principal.childId(), date, true);
  }

  private Map<String, Object> loadActive(String childId, LocalDate date, boolean dad) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT * FROM dad_note
        WHERE child_id = ? AND target_date = ? AND revoked_at IS NULL
        ORDER BY updated_at DESC, created_at DESC, id DESC
        """,
        childId, java.sql.Date.valueOf(date));
    if (rows.isEmpty()) {
      return null;
    }
    return view(rows.getFirst(), dad);
  }

  private Map<String, Object> view(Map<String, Object> row, boolean dad) {
    String transcript = row.get("transcript") == null ? null : String.valueOf(row.get("transcript"));
    boolean transcriptAvailable = props.isWhisperDeployed() && transcript != null && !transcript.isBlank();
    boolean hasAudio = row.get("audio_media_id") != null;
    if (hasAudio) {
      try {
        Map<String, Object> media = mediaService.load((String) row.get("audio_media_id"));
        if ("deleted".equals(media.get("status")) || media.get("deleted_at") != null) {
          hasAudio = false;
        }
        Object exp = row.get("audio_expires_at");
        if (exp instanceof java.sql.Timestamp ts && ts.toInstant().isBefore(clock.instant())) {
          hasAudio = false;
        }
      } catch (Exception e) {
        hasAudio = false;
      }
    }
    if (!hasAudio && (row.get("content") == null || String.valueOf(row.get("content")).isBlank())
        && "VOICE".equals(row.get("content_type"))) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("id", row.get("id"));
    view.put("targetDate", row.get("target_date").toString());
    view.put("contentType", row.get("content_type"));
    view.put("content", row.get("content"));
    view.put("hasAudio", hasAudio);
    view.put("audioMediaId", hasAudio ? row.get("audio_media_id") : null);
    view.put("durationSec", row.get("duration_sec"));
    view.put("transcribe", row.get("transcribe"));
    view.put("transcriptAvailable", transcriptAvailable);
    view.put("transcript", transcriptAvailable ? transcript : null);
    view.put("readAt", ts(row.get("read_at")));
    view.put("playedAt", ts(row.get("played_at")));
    view.put("savedAt", ts(row.get("published_at")));
    view.put("version", row.get("version"));
    LocalDate target = LocalDate.parse(row.get("target_date").toString());
    LocalDate today = Times.businessDate(clock);
    view.put("editable", dad && !target.isAfter(today.plusDays(1)));
    return view;
  }

  private void requireTodayOrTomorrow(LocalDate date) {
    LocalDate today = Times.businessDate(clock);
    if (!date.equals(today) && !date.equals(today.plusDays(1))) {
      throw ApiException.conflict("DATE_ROLLED_OVER", "只能给今天或明天留言", Map.of("serverBusinessDate", today.toString()));
    }
  }

  private void requireWritablePutDate(LocalDate date, LocalDate today) {
    if (date.isAfter(today.plusDays(1))) {
      throw ApiException.conflict("DATE_ROLLED_OVER", "只能给今天、明天或历史日期留言", Map.of("serverBusinessDate", today.toString()));
    }
  }

  private String ts(Object value) {
    if (value instanceof java.sql.Timestamp t) {
      return Times.format(t.toInstant());
    }
    return null;
  }
}
