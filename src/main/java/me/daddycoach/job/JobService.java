package me.daddycoach.job;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.Jsons;
import me.daddycoach.common.Times;
import me.daddycoach.common.Ulids;
import me.daddycoach.learning.LearningScope;
import me.daddycoach.security.AuthPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class JobService {
  private final JdbcTemplate jdbc;
  private final Jsons jsons;
  private final Clock clock;
  private final LearningScope learningScope;

  public JobService(JdbcTemplate jdbc, Jsons jsons, Clock clock, LearningScope learningScope) {
    this.jdbc = jdbc;
    this.jsons = jsons;
    this.clock = clock;
    this.learningScope = learningScope;
  }

  public String create(AuthPrincipal principal, String jobType, Map<String, Object> input, String retryOfJobId) {
    if (learningScope.disabled() && learningScope.isLearningJob(jobType)) {
      throw ApiException.featureDisabled();
    }
    String id = Ulids.next();
    jdbc.update(
        """
        INSERT INTO job (id, family_id, principal_type, principal_id, job_type, status, input_ref, retry_of_job_id, deadline_at)
        VALUES (?,?,?,?,?,'queued',?::jsonb,?,?)
        """,
        id, principal.familyId(), principal.isDevice() ? "device" : "dad", principal.principalId(),
        canonicalType(jobType), jsons.write(input == null ? Map.of() : input), retryOfJobId,
        java.sql.Timestamp.from(clock.instant().plus(30, ChronoUnit.SECONDS)));
    return id;
  }

  public void markRunning(String jobId) {
    jdbc.update("UPDATE job SET status = 'running', started_at = now() WHERE id = ?", jobId);
  }

  public void succeed(String jobId, Map<String, Object> result) {
    jdbc.update(
        "UPDATE job SET status = 'succeeded', result = ?::jsonb, degraded = false, finished_at = now() WHERE id = ?",
        jsons.write(result), jobId);
  }

  public void fail(String jobId, String reason, boolean timeout) {
    jdbc.update(
        "UPDATE job SET status = ?, failure_reason = ?, degraded = true, finished_at = now() WHERE id = ?",
        timeout ? "timeout" : "failed", reason, jobId);
  }

  public Map<String, Object> get(AuthPrincipal principal, String id) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "SELECT * FROM job WHERE id = ? AND principal_id = ?", id, principal.principalId());
    if (rows.isEmpty()) {
      throw ApiException.notFound();
    }
    Map<String, Object> row = rows.getFirst();
    String jobType = canonicalType(String.valueOf(row.get("job_type")));
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("jobId", row.get("id"));
    data.put("jobType", jobType);
    data.put("status", row.get("status"));
    data.put("degraded", row.get("degraded"));
    data.put("result", parseResult(jobType, row.get("result"), String.valueOf(row.get("status"))));
    data.put("failureReason", row.get("failure_reason"));
    data.put("fallback", fallback(jobType, String.valueOf(row.get("status"))));
    data.put("createdAt", formatTs(row.get("created_at")));
    data.put("finishedAt", formatTs(row.get("finished_at")));
    return data;
  }

  public static String canonicalType(String jobType) {
    if (jobType == null) {
      return null;
    }
    if ("MATH_TURN".equals(jobType)) {
      return "MATH_GUIDE";
    }
    return jobType;
  }

  private Object parseResult(String jobType, Object raw, String status) {
    if (!"succeeded".equals(status) || raw == null) {
      return null;
    }
    Map<String, Object> parsed = raw instanceof Map<?, ?> map
        ? cast(map)
        : jsons.map(raw);
    return switch (jobType) {
      case "RECOGNITION_OCR" -> Map.of("recognitionId", parsed.get("recognitionId"));
      case "MATH_GUIDE" -> {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessionId", parsed.get("sessionId"));
        m.put("turnId", parsed.get("turnId"));
        yield m;
      }
      case "VARIANT_GENERATE" -> {
        Map<String, Object> m = new LinkedHashMap<>();
        if (parsed.get("sessionId") != null) {
          m.put("sessionId", parsed.get("sessionId"));
        }
        if (parsed.get("mistakeId") != null) {
          m.put("mistakeId", parsed.get("mistakeId"));
        }
        m.put("variantIds", parsed.getOrDefault("variantIds", List.of()));
        yield m;
      }
      case "FAMILY_DATA_WIPE" -> parsed;
      case "DAD_NOTE_TRANSCODE" -> {
        Map<String, Object> m = new LinkedHashMap<>();
        Object mediaId = parsed.get("mediaId") != null ? parsed.get("mediaId") : parsed.get("audioKey");
        m.put("audioKey", mediaId);
        m.put("mediaId", mediaId);
        m.put("durationSec", parsed.get("durationSec"));
        m.put("status", "ready");
        yield m;
      }
      default -> parsed;
    };
  }

  private Object fallback(String jobType, String status) {
    if (!"failed".equals(status) && !"timeout".equals(status)) {
      return null;
    }
    if ("MATH_GUIDE".equals(jobType)) {
      return Map.of("action", "manual_confirm", "message", "暂时无法生成引导，可以先写下你的想法，或请爸爸帮忙");
    }
    if ("RECOGNITION_OCR".equals(jobType)) {
      return Map.of("action", "manual_confirm", "message", "暂时无法识别，可以手动输入或稍后重试");
    }
    return null;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> cast(Map<?, ?> map) {
    return (Map<String, Object>) map;
  }

  private String formatTs(Object value) {
    if (value instanceof java.sql.Timestamp ts) {
      return Times.format(ts.toInstant());
    }
    return null;
  }
}
