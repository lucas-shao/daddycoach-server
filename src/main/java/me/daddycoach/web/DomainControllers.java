package me.daddycoach.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.LocalDate;
import java.util.Map;
import me.daddycoach.activity.ActivityService;
import me.daddycoach.checkin.CheckInService;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.note.DadNoteService;
import me.daddycoach.plan.PlanService;
import me.daddycoach.reason.IncompleteReasonService;
import me.daddycoach.security.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class DomainControllers {
  private final PlanService planService;
  private final CheckInService checkInService;
  private final ActivityService activityService;
  private final IncompleteReasonService reasonService;
  private final DadNoteService dadNoteService;
  private final JdbcTemplate jdbc;

  public DomainControllers(PlanService planService, CheckInService checkInService, ActivityService activityService,
                           IncompleteReasonService reasonService, DadNoteService dadNoteService, JdbcTemplate jdbc) {
    this.planService = planService;
    this.checkInService = checkInService;
    this.activityService = activityService;
    this.reasonService = reasonService;
    this.dadNoteService = dadNoteService;
    this.jdbc = jdbc;
  }

  @GetMapping("/home")
  public ApiResponse<Map<String, Object>> home(@RequestParam(required = false) String date) {
    return ApiResponse.ok(checkInService.home(AuthContext.require(), date == null ? null : LocalDate.parse(date)), RequestIds.current());
  }

  @GetMapping("/greetings/today")
  public ApiResponse<Map<String, Object>> greetings() {
    return ApiResponse.ok(checkInService.greetingsToday(AuthContext.require()), RequestIds.current());
  }

  @GetMapping("/weekly-plans/{weekStart}")
  public ApiResponse<Map<String, Object>> getWeek(@PathVariable String weekStart) {
    return ApiResponse.ok(planService.getWeek(AuthContext.require(), LocalDate.parse(weekStart)), RequestIds.current());
  }

  @PutMapping("/weekly-plans/{weekStart}")
  public ApiResponse<Map<String, Object>> saveWeek(@PathVariable String weekStart, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(planService.saveWeek(AuthContext.require(), LocalDate.parse(weekStart), body), RequestIds.current());
  }

  @PostMapping("/weekly-plans/{weekStart}/copy-preview")
  public ApiResponse<Map<String, Object>> copyPreview(@PathVariable String weekStart, @RequestBody(required = false) Map<String, Object> body) {
    String mode = body == null || body.get("mode") == null ? "merge" : String.valueOf(body.get("mode"));
    return ApiResponse.ok(planService.copyPreview(AuthContext.require(), LocalDate.parse(weekStart), mode), RequestIds.current());
  }

  @GetMapping("/activity-types")
  public ApiResponse<Map<String, Object>> types() {
    return ApiResponse.ok(planService.listActivityTypes(AuthContext.require()), RequestIds.current());
  }

  @PostMapping("/activity-types")
  public ApiResponse<Map<String, Object>> createType(@RequestBody Map<String, Object> body) {
    return ApiResponse.ok(planService.createActivityType(AuthContext.require(), body), RequestIds.current());
  }

  @PatchMapping("/activity-types/{id}")
  public ApiResponse<Map<String, Object>> patchType(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(planService.patchActivityType(AuthContext.require(), id, body), RequestIds.current());
  }

  @GetMapping("/check-ins")
  public ApiResponse<Map<String, Object>> month(@RequestParam String month) {
    return ApiResponse.ok(checkInService.month(AuthContext.require(), month), RequestIds.current());
  }

  @GetMapping("/check-ins/{date}")
  public ApiResponse<Map<String, Object>> day(@PathVariable String date) {
    return ApiResponse.ok(checkInService.dayDetail(AuthContext.require(), LocalDate.parse(date)), RequestIds.current());
  }

  @GetMapping("/daily-optional-assignments")
  public ApiResponse<Map<String, Object>> assignment(@RequestParam(required = false) String date) {
    return ApiResponse.ok(checkInService.getAssignment(AuthContext.require(), date == null ? null : LocalDate.parse(date)), RequestIds.current());
  }

  @PostMapping("/daily-optional-assignments/{id}/start")
  public ApiResponse<Map<String, Object>> start(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(checkInService.startAssignment(AuthContext.require(), id, body), RequestIds.current());
  }

  @PostMapping("/daily-optional-assignments/{id}/swap")
  public ApiResponse<Map<String, Object>> swap(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(checkInService.swapAssignment(AuthContext.require(), id, body), RequestIds.current());
  }

  @PostMapping("/activity-records")
  public ApiResponse<Map<String, Object>> createRecord(@RequestBody Map<String, Object> body) {
    return ApiResponse.ok(activityService.create(AuthContext.require(), body), RequestIds.current());
  }

  @GetMapping("/activity-records")
  public ApiResponse<Map<String, Object>> listRecords(
      @RequestParam(required = false) String activityTypeId,
      @RequestParam(required = false) String from,
      @RequestParam(required = false) String to,
      @RequestParam(required = false) Integer limit) {
    return ApiResponse.ok(activityService.list(AuthContext.require(), activityTypeId, from, to, limit), RequestIds.current());
  }

  @PatchMapping("/activity-records/{id}")
  public ApiResponse<Map<String, Object>> patchRecord(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(activityService.patch(AuthContext.require(), id, body), RequestIds.current());
  }

  @DeleteMapping("/activity-records/{id}")
  public ApiResponse<Object> deleteRecord(@PathVariable String id, @RequestParam(required = false) Integer version) {
    activityService.delete(AuthContext.require(), id, version);
    return ApiResponse.ok(null, RequestIds.current());
  }

  @GetMapping("/personal-bests")
  public ApiResponse<Map<String, Object>> pbs() {
    return ApiResponse.ok(activityService.personalBests(AuthContext.require()), RequestIds.current());
  }

  @GetMapping("/personal-bests/{typeId}/events")
  public ApiResponse<Map<String, Object>> pbEvents(@PathVariable String typeId) {
    return ApiResponse.ok(activityService.events(AuthContext.require(), typeId), RequestIds.current());
  }

  @PostMapping("/celebrations/{eventId}/receipt")
  public ApiResponse<Map<String, Object>> receipt(@PathVariable String eventId, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(activityService.receipt(AuthContext.require(), eventId, body), RequestIds.current());
  }

  @PostMapping("/incomplete-reasons/voices")
  public ApiResponse<Map<String, Object>> reasonVoice(@RequestPart("file") MultipartFile file) {
    return ApiResponse.ok(reasonService.uploadVoice(AuthContext.require(), file), RequestIds.current());
  }

  @PostMapping("/incomplete-reasons")
  public ApiResponse<Map<String, Object>> submitReason(@RequestBody Map<String, Object> body) {
    return ApiResponse.ok(reasonService.submit(AuthContext.require(), body), RequestIds.current());
  }

  @PatchMapping("/incomplete-reasons/{id}")
  public ApiResponse<Map<String, Object>> patchReason(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(reasonService.patch(AuthContext.require(), id, body), RequestIds.current());
  }

  @DeleteMapping("/incomplete-reasons/{id}")
  public ApiResponse<Map<String, Object>> withdrawReason(@PathVariable String id, @RequestParam(required = false) Integer version) {
    return ApiResponse.ok(reasonService.withdraw(AuthContext.require(), id, version), RequestIds.current());
  }

  @GetMapping("/incomplete-reasons/{id}/voice")
  public void reasonVoiceStream(@PathVariable String id, HttpServletRequest request, HttpServletResponse response) {
    reasonService.streamVoice(AuthContext.require(), id, request, response);
  }

  @DeleteMapping("/incomplete-reasons/{id}/content")
  public ApiResponse<Object> deleteReasonContent(@PathVariable String id) {
    reasonService.deleteContent(AuthContext.require(), id);
    return ApiResponse.ok(null, RequestIds.current());
  }

  @PostMapping("/dad-notes/{date}/audio")
  public ApiResponse<Map<String, Object>> noteAudio(@PathVariable String date, @RequestPart("file") MultipartFile file) {
    return ApiResponse.ok(dadNoteService.uploadAudio(AuthContext.require(), LocalDate.parse(date), file), RequestIds.current());
  }

  @GetMapping("/dad-notes/{date}")
  public ApiResponse<Map<String, Object>> getNote(@PathVariable String date) {
    return ApiResponse.ok(dadNoteService.get(AuthContext.require(), LocalDate.parse(date)), RequestIds.current());
  }

  @PutMapping("/dad-notes/{date}")
  public ApiResponse<Map<String, Object>> putNote(@PathVariable String date, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(dadNoteService.put(AuthContext.require(), LocalDate.parse(date), body), RequestIds.current());
  }

  @DeleteMapping("/dad-notes/{date}")
  public ApiResponse<Object> deleteNote(@PathVariable String date, @RequestParam(required = false) Integer version) {
    dadNoteService.delete(AuthContext.require(), LocalDate.parse(date), version);
    return ApiResponse.ok(null, RequestIds.current());
  }

  @PostMapping("/dad-notes/{id}/read")
  public ApiResponse<Map<String, Object>> readNote(@PathVariable String id) {
    return ApiResponse.ok(dadNoteService.markRead(AuthContext.require(), id), RequestIds.current());
  }

  @PostMapping("/dad-notes/{id}/played")
  public ApiResponse<Map<String, Object>> playedNote(@PathVariable String id) {
    return ApiResponse.ok(dadNoteService.markPlayed(AuthContext.require(), id), RequestIds.current());
  }

  @GetMapping("/dad-photo-assets")
  public ApiResponse<Map<String, Object>> photos() {
    var p = AuthContext.require();
    var items = jdbc.queryForList("SELECT id, media_id AS \"mediaId\", scene, expression, display_order AS \"displayOrder\", is_active AS \"isActive\", version FROM dad_photo_asset WHERE family_id = ?", p.familyId());
    return ApiResponse.ok(Map.of("items", items, "assetsVersion", 1), RequestIds.current());
  }

  @GetMapping("/dad-voice-clips")
  public ApiResponse<Map<String, Object>> clips(@RequestParam(required = false) String scene) {
    var p = AuthContext.require();
    var items = scene == null
        ? jdbc.queryForList("SELECT id, media_id AS \"mediaId\", scene, duration_ms AS \"durationMs\", source, is_active AS \"isActive\", version FROM dad_voice_clip WHERE family_id = ?", p.familyId())
        : jdbc.queryForList("SELECT id, media_id AS \"mediaId\", scene, duration_ms AS \"durationMs\", source, is_active AS \"isActive\", version FROM dad_voice_clip WHERE family_id = ? AND scene = ?", p.familyId(), scene);
    return ApiResponse.ok(Map.of("items", items, "assetsVersion", 1), RequestIds.current());
  }

  @GetMapping("/jobs/{id}")
  public ApiResponse<Map<String, Object>> job(@PathVariable String id) {
    var p = AuthContext.require();
    var rows = jdbc.queryForList("SELECT * FROM job WHERE id = ? AND principal_id = ?", id, p.principalId());
    if (rows.isEmpty()) {
      throw me.daddycoach.common.ApiException.notFound();
    }
    var row = rows.getFirst();
    return ApiResponse.ok(Map.of(
        "jobId", row.get("id"),
        "jobType", row.get("job_type"),
        "status", row.get("status"),
        "degraded", row.get("degraded"),
        "failureReason", row.get("failure_reason") == null ? "" : row.get("failure_reason")
    ), RequestIds.current());
  }
}
