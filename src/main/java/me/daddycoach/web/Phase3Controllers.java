package me.daddycoach.web;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import me.daddycoach.challenge.ChallengeService;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.english.EnglishService;
import me.daddycoach.privacy.FamilyDataService;
import me.daddycoach.security.AuthContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class Phase3Controllers {
  private final ChallengeService challengeService;
  private final EnglishService englishService;
  private final FamilyDataService familyDataService;

  public Phase3Controllers(ChallengeService challengeService, EnglishService englishService,
                           FamilyDataService familyDataService) {
    this.challengeService = challengeService;
    this.englishService = englishService;
    this.familyDataService = familyDataService;
  }

  @GetMapping("/daily-challenges")
  public ApiResponse<Map<String, Object>> challenges(@RequestParam(required = false) String date) {
    return ApiResponse.ok(
        challengeService.list(AuthContext.require(), date == null ? null : LocalDate.parse(date)),
        RequestIds.current());
  }

  @GetMapping("/daily-challenges/{id}")
  public ApiResponse<Map<String, Object>> challenge(@PathVariable String id) {
    return ApiResponse.ok(challengeService.get(AuthContext.require(), id), RequestIds.current());
  }

  @GetMapping("/mistakes")
  public ApiResponse<Map<String, Object>> mistakes(
      HttpServletRequest request,
      @RequestParam(required = false) String mastery,
      @RequestParam(required = false) String from,
      @RequestParam(required = false) String to,
      @RequestParam(required = false) Integer limit,
      @RequestParam(required = false) String cursor) {
    List<String> masteryValues = request.getParameterValues("mastery") == null
        ? List.of()
        : Arrays.asList(request.getParameterValues("mastery"));
    return ApiResponse.ok(
        challengeService.listMistakes(AuthContext.require(), mastery, masteryValues, from, to, limit, cursor),
        RequestIds.current());
  }

  @GetMapping("/mistakes/{id}")
  public ApiResponse<Map<String, Object>> mistake(@PathVariable String id) {
    return ApiResponse.ok(challengeService.mistakeDetail(AuthContext.require(), id), RequestIds.current());
  }

  @PostMapping("/mistakes/{id}/practice")
  public ApiResponse<Map<String, Object>> practice(@PathVariable String id) {
    return ApiResponse.ok(challengeService.practice(AuthContext.require(), id), RequestIds.current());
  }

  @GetMapping("/english/phrases")
  public ApiResponse<Map<String, Object>> phrases(
      HttpServletRequest request,
      @RequestParam(required = false) Integer limit,
      @RequestParam(required = false) String exclude) {
    List<String> excludeValues = request.getParameterValues("exclude") == null
        ? List.of()
        : Arrays.asList(request.getParameterValues("exclude"));
    return ApiResponse.ok(englishService.phrases(AuthContext.require(), limit, exclude, excludeValues), RequestIds.current());
  }

  @PostMapping("/english/sessions")
  public ApiResponse<Map<String, Object>> createEnglish(@RequestBody Map<String, Object> body) {
    return ApiResponse.ok(englishService.createSession(AuthContext.require(), body), RequestIds.current());
  }

  @GetMapping("/english/sessions/{id}")
  public ApiResponse<Map<String, Object>> getEnglish(@PathVariable String id) {
    return ApiResponse.ok(englishService.getSession(AuthContext.require(), id), RequestIds.current());
  }

  @PostMapping("/english/sessions/{id}/attempts")
  public ApiResponse<Map<String, Object>> englishAttempt(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(englishService.attempt(AuthContext.require(), id, body), RequestIds.current());
  }

  @DeleteMapping("/english/attempts/{id}/recording")
  public ApiResponse<Object> deleteRecording(@PathVariable String id) {
    englishService.deleteRecording(AuthContext.require(), id);
    return ApiResponse.ok(null, RequestIds.current());
  }

  @DeleteMapping("/learning-records/{type}/{id}")
  public ApiResponse<Object> deleteLearning(@PathVariable String type, @PathVariable String id) {
    familyDataService.deleteLearningRecord(AuthContext.require(), type, id);
    return ApiResponse.ok(null, RequestIds.current());
  }

  @DeleteMapping("/family/data")
  public ResponseEntity<ApiResponse<Map<String, Object>>> wipe(@RequestBody Map<String, Object> body) {
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .body(ApiResponse.ok(familyDataService.wipeFamily(AuthContext.require(), body), RequestIds.current()));
  }
}
