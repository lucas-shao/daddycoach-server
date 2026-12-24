package me.daddycoach.recognition;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.ai.AIAdapter;
import me.daddycoach.ai.AIResult;
import me.daddycoach.ai.AIStatus;
import me.daddycoach.ai.AITask;
import me.daddycoach.ai.AITaskType;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Ulids;
import me.daddycoach.job.JobService;
import me.daddycoach.media.MediaService;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class RecognitionService {
  private final JdbcTemplate jdbc;
  private final Jsons jsons;
  private final Clock clock;
  private final AIAdapter aiAdapter;
  private final JobService jobService;
  private final MediaService mediaService;

  public RecognitionService(JdbcTemplate jdbc, Jsons jsons, Clock clock, AIAdapter aiAdapter,
                            JobService jobService, MediaService mediaService) {
    this.jdbc = jdbc;
    this.jsons = jsons;
    this.clock = clock;
    this.aiAdapter = aiAdapter;
    this.jobService = jobService;
    this.mediaService = mediaService;
  }

  @Transactional
  public Map<String, Object> createJson(AuthPrincipal principal, Map<String, Object> body) {
    return create(principal, body, Map.of());
  }

  @Transactional
  public Map<String, Object> createMultipart(AuthPrincipal principal, String metaJson, Map<String, MultipartFile> crops) {
    Map<String, Object> body;
    try {
      body = jsons.mapper().readValue(metaJson, new TypeReference<Map<String, Object>>() {});
    } catch (Exception e) {
      throw ApiException.badRequest("参数格式错误");
    }
    return create(principal, body, crops == null ? Map.of() : crops);
  }

  public Map<String, Object> get(AuthPrincipal principal, String id) {
    AuthService.requireDevice(principal);
    Map<String, Object> rec = load(principal.childId(), id);
    List<Map<String, Object>> regions = jdbc.queryForList(
        "SELECT * FROM recognition_region WHERE recognition_id = ? ORDER BY region_order", id);
    List<Map<String, Object>> regionViews = new ArrayList<>();
    for (Map<String, Object> region : regions) {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("regionId", region.get("id"));
      view.put("order", region.get("region_order"));
      view.put("text", region.get("text"));
      view.put("confidence", region.get("confidence"));
      view.put("uncertainTokens", jsonList(region.get("uncertain_tokens")));
      view.put("warnings", jsonList(region.get("warnings")));
      regionViews.add(view);
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("id", rec.get("id"));
    data.put("subject", rec.get("subject"));
    data.put("status", rec.get("status"));
    data.put("regions", regionViews);
    if ("failed".equals(rec.get("status"))) {
      String reason = "AI_UNAVAILABLE";
      if (rec.get("job_id") != null) {
        List<Map<String, Object>> jobs = jdbc.queryForList("SELECT failure_reason FROM job WHERE id = ?", rec.get("job_id"));
        if (!jobs.isEmpty() && jobs.getFirst().get("failure_reason") != null) {
          reason = String.valueOf(jobs.getFirst().get("failure_reason"));
        }
      }
      data.put("ai", Map.of("status", "degraded", "reason", reason, "retryable", true));
    } else {
      data.put("ai", Map.of("status", "ok"));
    }
    return data;
  }

  @Transactional
  public Map<String, Object> confirm(AuthPrincipal principal, String id, Map<String, Object> body) {
    AuthService.requireDevice(principal);
    Map<String, Object> rec = load(principal.childId(), id);
    String subject = body.get("subject") == null ? String.valueOf(rec.get("subject")) : String.valueOf(body.get("subject"));
    String orderedText = body.get("orderedText") == null ? "" : String.valueOf(body.get("orderedText")).trim();
    if (orderedText.isBlank()) {
      throw ApiException.validation("请确认识别内容", List.of());
    }
    boolean edited = Boolean.TRUE.equals(body.get("edited"));
    jdbc.update(
        "UPDATE recognition SET status = 'confirmed', confirmed_at = now(), confirmed_text = ?, edited = ?, subject = ?, updated_at = now() WHERE id = ?",
        orderedText, edited, subject, id);
    List<Map<String, Object>> regions = jdbc.queryForList(
        "SELECT crop_media_id FROM recognition_region WHERE recognition_id = ?", id);
    for (Map<String, Object> region : regions) {
      if (region.get("crop_media_id") != null) {
        String mediaId = String.valueOf(region.get("crop_media_id"));
        try {
          Map<String, Object> media = mediaService.load(mediaId);
          mediaService.markDeleted(mediaId, media);
        } catch (ApiException ignored) {
        }
      }
    }
    return Map.of("id", id, "subject", subject, "status", "confirmed", "orderedText", orderedText, "edited", edited);
  }

  private Map<String, Object> create(AuthPrincipal principal, Map<String, Object> body, Map<String, MultipartFile> crops) {
    AuthService.requireDevice(principal);
    String subject = String.valueOf(body.get("subject"));
    if (!"math".equals(subject) && !"english".equals(subject)) {
      throw ApiException.validation("请选择数学或英文", List.of());
    }
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> regions = body.get("regions") instanceof List<?> list
        ? (List<Map<String, Object>>) list
        : List.of();
    if ("math".equals(subject) && regions.size() != 1) {
      throw ApiException.validation("数学每次圈选 1 道题", List.of());
    }
    if ("english".equals(subject) && (regions.isEmpty() || regions.size() > 5)) {
      throw ApiException.validation("英文每次圈选 1 到 5 个区域", List.of());
    }
    String retryOf = body.get("retryOfJobId") == null ? null : String.valueOf(body.get("retryOfJobId"));
    String recognitionId = Ulids.next();
    String jobId = jobService.create(principal, "RECOGNITION_OCR",
        Map.of("recognitionId", recognitionId, "subject", subject), retryOf);
    jdbc.update(
        "INSERT INTO recognition (id, child_id, subject, status, job_id) VALUES (?,?,?,'queued',?)",
        recognitionId, principal.childId(), subject, jobId);
    int index = 0;
    for (Map<String, Object> region : regions) {
      index++;
      int order = region.get("order") == null ? index : ((Number) region.get("order")).intValue();
      String mediaId = region.get("mediaId") == null ? null : String.valueOf(region.get("mediaId"));
      if (mediaId == null || mediaId.isBlank() || "null".equals(mediaId)) {
        MultipartFile crop = crops.get("crop" + order);
        if (crop == null) {
          crop = crops.get("crop" + index);
        }
        if (crop == null || crop.isEmpty()) {
          throw ApiException.validation("请提供裁图", List.of());
        }
        mediaId = String.valueOf(mediaService.upload(principal, "RECOGNITION_CROP", crop).get("mediaId"));
      } else {
        Map<String, Object> media = mediaService.load(mediaId);
        if (!principal.familyId().equals(media.get("family_id")) || !"RECOGNITION_CROP".equals(media.get("purpose"))) {
          throw ApiException.forbidden("MEDIA_NOT_ACCESSIBLE", "这份内容现在不能打开");
        }
      }
      Object path = region.get("normalizedPath");
      jdbc.update(
          """
          INSERT INTO recognition_region (id, recognition_id, region_order, crop_media_id, normalized_path)
          VALUES (?,?,?,?,?::jsonb)
          """,
          Ulids.next(), recognitionId, order, mediaId, path == null ? null : jsons.write(path));
    }
    runOcr(principal, recognitionId, jobId, subject, regions.size());
    return Map.of("recognitionId", recognitionId, "jobId", jobId, "status", "queued");
  }

  private void runOcr(AuthPrincipal principal, String recognitionId, String jobId, String subject, int regionCount) {
    jobService.markRunning(jobId);
    jdbc.update("UPDATE recognition SET status = 'running', updated_at = now() WHERE id = ?", recognitionId);
    AITask<Map> task = new AITask<>(
        AITaskType.RECOGNITION_OCR,
        "subject=" + subject + " regionCount=" + regionCount,
        List.of(),
        Map.class,
        "{}",
        Instant.now().plusSeconds(30),
        AITask.Priority.FOREGROUND);
    @SuppressWarnings("unchecked")
    AIResult<Map<String, Object>> result = (AIResult<Map<String, Object>>) (AIResult<?>) aiAdapter.run(task);
    if (result.status() != AIStatus.OK || result.value() == null) {
      String reason = result.failure() == null ? "AI_UNAVAILABLE" : result.failure().name();
      jobService.fail(jobId, reason, result.failure() != null && "AI_TIMEOUT".equals(result.failure().name()));
      jdbc.update("UPDATE recognition SET status = 'failed', updated_at = now() WHERE id = ?", recognitionId);
      return;
    }
    Object rawRegions = result.value().get("regions");
    List<Map<String, Object>> stored = jdbc.queryForList(
        "SELECT * FROM recognition_region WHERE recognition_id = ? ORDER BY region_order", recognitionId);
    List<?> ocrRegions = rawRegions instanceof List<?> list ? list : List.of();
    for (int i = 0; i < stored.size(); i++) {
      Map<String, Object> ocr = i < ocrRegions.size() && ocrRegions.get(i) instanceof Map<?, ?> m
          ? cast(m) : Map.of("text", "", "confidence", 0.5, "uncertainTokens", List.of(), "warnings", List.of());
      jdbc.update(
          """
          UPDATE recognition_region SET text = ?, confidence = ?, uncertain_tokens = ?::jsonb, warnings = ?::jsonb
          WHERE id = ?
          """,
          ocr.get("text"), ocr.get("confidence"),
          jsons.write(ocr.getOrDefault("uncertainTokens", List.of())),
          jsons.write(ocr.getOrDefault("warnings", List.of())),
          stored.get(i).get("id"));
    }
    jdbc.update("UPDATE recognition SET status = 'succeeded', updated_at = now() WHERE id = ?", recognitionId);
    jobService.succeed(jobId, Map.of("recognitionId", recognitionId));
  }

  private Map<String, Object> load(String childId, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM recognition WHERE id = ? AND child_id = ?", id, childId);
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    return rows.getFirst();
  }

  private List<Object> jsonList(Object raw) {
    if (raw == null) {
      return List.of();
    }
    try {
      return jsons.mapper().readValue(String.valueOf(raw), new TypeReference<List<Object>>() {});
    } catch (Exception e) {
      return List.of();
    }
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> cast(Map<?, ?> map) {
    return (Map<String, Object>) map;
  }
}
