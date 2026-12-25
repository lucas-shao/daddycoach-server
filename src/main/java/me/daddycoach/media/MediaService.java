package me.daddycoach.media;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class MediaService {
  private final JdbcTemplate jdbc;
  private final DaddyCoachProperties props;
  private final Clock clock;
  private final AudioTranscoder audioTranscoder;

  public MediaService(JdbcTemplate jdbc, DaddyCoachProperties props, Clock clock, AudioTranscoder audioTranscoder) {
    this.jdbc = jdbc;
    this.props = props;
    this.clock = clock;
    this.audioTranscoder = audioTranscoder;
  }

  @Transactional
  public Map<String, Object> upload(AuthPrincipal principal, String purpose, MultipartFile file) {
    AuthService.requireDadOrDevice(principal);
    if (purpose == null || file == null || file.isEmpty()) {
      throw ApiException.badRequest("参数格式错误");
    }
    try {
      byte[] bytes = file.getBytes();
      if (bytes.length > MediaTypeDetector.maxBytes(purpose)) {
        throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "文件太大了，请换一个小一点的");
      }
      MediaTypeDetector.Detected detected = MediaTypeDetector.detect(bytes, file.getContentType());
      if (!MediaTypeDetector.allowed(purpose, detected)) {
        throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "文件实际格式不在允许范围内");
      }
      byte[] stored = bytes;
      String storedMime = detected.mime();
      if (MediaTypeDetector.isAudioPurpose(purpose)) {
        String canonical = MediaTypeDetector.canonicalAudioMime(detected.mime());
        if (canonical != null) {
          storedMime = canonical;
        }
      }
      Integer durationMs = probeDurationMs(bytes, detected);
      if (MediaTypeDetector.isAudioPurpose(purpose) && MediaTypeDetector.needsTranscode(detected)) {
        AudioTranscoder.TranscodeResult transcoded = audioTranscoder.transcodeToM4a(bytes, detected.mime());
        stored = transcoded.bytes();
        storedMime = "audio/mp4";
        durationMs = transcoded.durationMs();
      } else if (MediaTypeDetector.isAudioPurpose(purpose) && (durationMs == null || durationMs <= 0)
          && audioTranscoder.available()) {
        Integer probed = audioTranscoder.probeDurationMs(stored, storedMime);
        if (probed != null) {
          durationMs = probed;
        }
      }
      validateDuration(purpose, durationMs);
      if (MediaTypeDetector.needsTranscode(detected) && (durationMs == null || durationMs <= 0)) {
        throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AUDIO_INVALID", "录音时长不符合要求");
      }
      String id = Ulids.next();
      String storageKey = principal.familyId() + "/" + id;
      Path dest = storagePath(storageKey);
      Files.createDirectories(dest.getParent());
      Files.write(dest, stored);
      Instant expires = expiryFor(purpose);
      String owner = principal.isDad() ? "dad" : "child";
      jdbc.update(
          """
          INSERT INTO media_asset (id, family_id, child_id, storage_key, media_type, byte_size, duration_ms, owner, purpose, status, expires_at)
          VALUES (?,?,?,?,?,?,?,?,?,'ready',?)
          """,
          id, principal.familyId(), principal.childId(), storageKey, storedMime, stored.length, durationMs, owner, purpose,
          expires == null ? null : java.sql.Timestamp.from(expires));
      Map<String, Object> data = new LinkedHashMap<>();
      data.put("mediaId", id);
      data.put("status", "ready");
      data.put("mediaType", storedMime);
      data.put("expiresAt", expires == null ? null : Times.format(expires));
      if (durationMs != null) {
        data.put("durationSec", durationMs / 1000.0);
      }
      return data;
    } catch (ApiException e) {
      throw e;
    } catch (Exception e) {
      throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "上传失败，请稍后再试");
    }
  }

  @Transactional
  public void delete(AuthPrincipal principal, String id) {
    AuthService.requireDadOrDevice(principal);
    Map<String, Object> media = load(id);
    assertFamily(principal, media);
    if (isReferenced(id)) {
      throw ApiException.conflict("STATE_CONFLICT", "这份媒体已被使用，请通过对应功能删除", null);
    }
    markDeleted(id, media);
  }

  public Map<String, Object> playback(AuthPrincipal principal, String id) {
    AuthService.requireDadOrDevice(principal);
    Map<String, Object> media = load(id);
    assertAccessible(principal, media);
    Instant expires = clock.instant().plus(props.getPlaybackTtlMinutes(), ChronoUnit.MINUTES);
    String ticket = sign(id, principal.principalId(), principal.kind().name(), expires);
    String url = props.playbackUrl(id, ticket);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("url", url);
    data.put("audioUrl", url);
    data.put("expiresAt", Times.format(expires));
    data.put("mediaType", media.get("media_type"));
    Object duration = media.get("duration_ms");
    data.put("durationSec", duration == null ? null : ((Number) duration).intValue() / 1000.0);
    return data;
  }

  public void stream(String id, String ticket, AuthPrincipal principal, HttpServletRequest request, HttpServletResponse response) {
    Map<String, Object> media = load(id);
    AuthPrincipal effective = principal;
    if (ticket != null && !ticket.isBlank()) {
      effective = verifyTicket(id, ticket);
    }
    if (effective == null || effective.kind() == AuthPrincipal.Kind.ANONYMOUS) {
      throw ApiException.unauthenticated();
    }
    assertAccessible(effective, media);
    Path path = storagePath((String) media.get("storage_key"));
    if (!Files.exists(path)) {
      throw ApiException.notFound();
    }
    try {
      long size = Files.size(path);
      String range = request.getHeader("Range");
      String mediaType = String.valueOf(media.get("media_type"));
      response.setHeader("Accept-Ranges", "bytes");
      response.setHeader("Cache-Control", "private, no-store");
      response.setHeader("Content-Type", mediaType);
      response.setContentType(mediaType);
      long start = 0;
      long end = size - 1;
      if (range != null && range.startsWith("bytes=")) {
        String spec = range.substring(6);
        String[] parts = spec.split("-", 2);
        if (!parts[0].isBlank()) {
          start = Long.parseLong(parts[0]);
        }
        if (parts.length > 1 && !parts[1].isBlank()) {
          end = Long.parseLong(parts[1]);
        }
        if (start > end || start >= size) {
          response.setStatus(416);
          response.setHeader("Content-Range", "bytes */" + size);
          return;
        }
        end = Math.min(end, size - 1);
        response.setStatus(206);
        response.setHeader("Content-Range", "bytes " + start + "-" + end + "/" + size);
      } else {
        response.setStatus(200);
      }
      long len = end - start + 1;
      response.setHeader("Content-Length", String.valueOf(len));
      try (InputStream in = Files.newInputStream(path); OutputStream out = response.getOutputStream()) {
        in.skipNBytes(start);
        byte[] buf = new byte[8192];
        long remaining = len;
        while (remaining > 0) {
          int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
          if (n < 0) {
            break;
          }
          out.write(buf, 0, n);
          remaining -= n;
        }
      }
    } catch (ApiException e) {
      throw e;
    } catch (Exception e) {
      throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "读取媒体失败");
    }
  }

  public Map<String, Object> load(String id) {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM media_asset WHERE id = ?", id);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  public void markDeleted(String id, Map<String, Object> media) {
    jdbc.update("UPDATE media_asset SET status = 'deleted', deleted_at = now(), updated_at = now() WHERE id = ?", id);
    try {
      Files.deleteIfExists(storagePath((String) media.get("storage_key")));
    } catch (Exception ignored) {
    }
  }

  public Path storagePath(String storageKey) {
    return Path.of(props.getMediaDir()).resolve(storageKey).normalize();
  }

  private void assertAccessible(AuthPrincipal principal, Map<String, Object> media) {
    assertFamily(principal, media);
    if ("deleted".equals(media.get("status")) || media.get("deleted_at") != null) {
      throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
    }
    Object expires = media.get("expires_at");
    if (expires instanceof java.sql.Timestamp ts && ts.toInstant().isBefore(clock.instant())) {
      throw new ApiException(HttpStatus.GONE, "MEDIA_EXPIRED", "这份内容已经过期");
    }
    String purpose = String.valueOf(media.get("purpose"));
    if ("INCOMPLETE_REASON_VOICE".equals(purpose) && principal.isDevice()) {
      throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
    }
    if ("DAD_NOTE_AUDIO".equals(purpose) && principal.isDevice()) {
      List<Map<String, Object>> notes = jdbc.queryForList(
          "SELECT * FROM dad_note WHERE audio_media_id = ? AND revoked_at IS NULL", media.get("id"));
      if (notes.isEmpty()) {
        throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
      }
      LocalDate target = ((java.sql.Date) notes.getFirst().get("target_date")).toLocalDate();
      if (target.isAfter(Times.businessDate(clock))) {
        throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
      }
    }
  }

  private void assertFamily(AuthPrincipal principal, Map<String, Object> media) {
    if (principal.familyId() == null || !principal.familyId().equals(media.get("family_id"))) {
      throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
    }
  }

  private boolean isReferenced(String id) {
    Integer notes = jdbc.queryForObject("SELECT COUNT(*) FROM dad_note WHERE audio_media_id = ? AND revoked_at IS NULL", Integer.class, id);
    Integer reasons = jdbc.queryForObject("SELECT COUNT(*) FROM incomplete_reason WHERE voice_asset_id = ? AND status = 'active'", Integer.class, id);
    Integer photos = jdbc.queryForObject("SELECT COUNT(*) FROM dad_photo_asset WHERE media_id = ? AND is_active = true", Integer.class, id);
    Integer clips = jdbc.queryForObject("SELECT COUNT(*) FROM dad_voice_clip WHERE media_id = ? AND is_active = true", Integer.class, id);
    return (notes != null && notes > 0) || (reasons != null && reasons > 0) || (photos != null && photos > 0) || (clips != null && clips > 0);
  }

  private Instant expiryFor(String purpose) {
    return switch (purpose) {
      case "RECOGNITION_CROP" -> clock.instant().plus(24, ChronoUnit.HOURS);
      case "ENGLISH_ATTEMPT_RECORDING" -> clock.instant().plus(7, ChronoUnit.DAYS);
      case "INCOMPLETE_REASON_VOICE", "DAD_NOTE_AUDIO" -> clock.instant().plus(30, ChronoUnit.DAYS);
      default -> null;
    };
  }

  private void validateDuration(String purpose, Integer durationMs) {
    if (durationMs == null) {
      return;
    }
    int max = switch (purpose) {
      case "INCOMPLETE_REASON_VOICE", "ENGLISH_ATTEMPT_RECORDING", "DAD_VOICE_CLIP" -> 30_000;
      case "DAD_NOTE_AUDIO" -> 60_000;
      default -> Integer.MAX_VALUE;
    };
    int min = "DAD_NOTE_AUDIO".equals(purpose) ? 1000 : 0;
    if (durationMs < min || durationMs > max) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AUDIO_INVALID", "录音时长不符合要求");
    }
  }

  private Integer probeDurationMs(byte[] bytes, MediaTypeDetector.Detected detected) {
    if ("audio/wav".equals(detected.mime())) {
      return WavParser.durationMs(bytes);
    }
    return null;
  }

  private String sign(String mediaId, String principalId, String kind, Instant expires) {
    String payload = mediaId + "." + principalId + "." + kind + "." + expires.getEpochSecond();
    String sig = Hashes.hmacSha256Hex(secret(), payload);
    return payload + "." + sig;
  }

  private AuthPrincipal verifyTicket(String mediaId, String ticket) {
    String[] parts = ticket.split("\\.");
    if (parts.length != 5) {
      throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
    }
    String payload = parts[0] + "." + parts[1] + "." + parts[2] + "." + parts[3];
    String expected = Hashes.hmacSha256Hex(secret(), payload);
    if (!Hashes.constantTimeEquals(expected, parts[4]) || !mediaId.equals(parts[0])) {
      throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
    }
    long exp = Long.parseLong(parts[3]);
    if (Instant.ofEpochSecond(exp).isBefore(clock.instant())) {
      throw new ApiException(HttpStatus.GONE, "MEDIA_EXPIRED", "播放地址已过期");
    }
    AuthPrincipal.Kind kind = AuthPrincipal.Kind.valueOf(parts[2]);
    String familyId;
    String childId;
    if (kind == AuthPrincipal.Kind.DEVICE) {
      List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM device_binding WHERE id = ?", parts[1]);
      if (rows.isEmpty() || rows.getFirst().get("revoked_at") != null) {
        throw ApiException.forbidden("DEVICE_REVOKED", "设备已撤销，请重新绑定");
      }
      familyId = (String) rows.getFirst().get("family_id");
    } else {
      List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM dad_session WHERE id = ?", parts[1]);
      if (rows.isEmpty() || rows.getFirst().get("revoked_at") != null) {
        throw ApiException.unauthenticated();
      }
      familyId = (String) rows.getFirst().get("family_id");
    }
    childId = jdbc.queryForObject("SELECT id FROM child_profile WHERE family_id = ?", String.class, familyId);
    return new AuthPrincipal(kind, familyId, childId, parts[1], kind == AuthPrincipal.Kind.DEVICE ? parts[1] : null,
        kind == AuthPrincipal.Kind.DAD ? parts[1] : null);
  }

  private String secret() {
    String s = props.getMediaHmacSecret();
    if (s == null || s.isBlank()) {
      throw new IllegalStateException("DADDYCOACH_MEDIA_HMAC_SECRET must be set");
    }
    return s;
  }
}
