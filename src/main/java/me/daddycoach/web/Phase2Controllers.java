package me.daddycoach.web;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.job.JobService;
import me.daddycoach.math.MathService;
import me.daddycoach.recognition.RecognitionService;
import me.daddycoach.report.ReportService;
import me.daddycoach.security.AuthContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

@RestController
@RequestMapping("/api/v1")
public class Phase2Controllers {
  private final RecognitionService recognitionService;
  private final MathService mathService;
  private final ReportService reportService;
  private final JobService jobService;

  public Phase2Controllers(RecognitionService recognitionService, MathService mathService,
                           ReportService reportService, JobService jobService) {
    this.recognitionService = recognitionService;
    this.mathService = mathService;
    this.reportService = reportService;
    this.jobService = jobService;
  }

  @PostMapping(value = "/recognitions", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ApiResponse<Map<String, Object>>> createRecognitionJson(@RequestBody Map<String, Object> body) {
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .body(ApiResponse.ok(recognitionService.createJson(AuthContext.require(), body), RequestIds.current()));
  }

  @PostMapping(value = "/recognitions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<ApiResponse<Map<String, Object>>> createRecognitionMultipart(HttpServletRequest request) throws Exception {
    if (!(request instanceof MultipartHttpServletRequest multipart)) {
      throw me.daddycoach.common.ApiException.badRequest("参数格式错误");
    }
    String meta = multipart.getParameter("meta");
    if ((meta == null || meta.isBlank()) && multipart.getFile("meta") != null) {
      meta = new String(multipart.getFile("meta").getBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
    if (meta == null || meta.isBlank()) {
      throw me.daddycoach.common.ApiException.badRequest("参数格式错误");
    }
    Map<String, MultipartFile> crops = new HashMap<>();
    multipart.getFileMap().forEach((name, file) -> {
      if (name.startsWith("crop")) {
        crops.put(name, file);
      }
    });
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .body(ApiResponse.ok(recognitionService.createMultipart(AuthContext.require(), meta, crops), RequestIds.current()));
  }

  @GetMapping("/recognitions/{id}")
  public ApiResponse<Map<String, Object>> getRecognition(@PathVariable String id) {
    return ApiResponse.ok(recognitionService.get(AuthContext.require(), id), RequestIds.current());
  }

  @PostMapping("/recognitions/{id}/confirm")
  public ApiResponse<Map<String, Object>> confirmRecognition(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(recognitionService.confirm(AuthContext.require(), id, body), RequestIds.current());
  }

  @PostMapping("/math/sessions")
  public ApiResponse<Map<String, Object>> createMathSession(@RequestBody Map<String, Object> body) {
    return ApiResponse.ok(mathService.createSession(AuthContext.require(), body), RequestIds.current());
  }

  @GetMapping("/math/sessions/{id}")
  public ApiResponse<Map<String, Object>> getMathSession(@PathVariable String id) {
    return ApiResponse.ok(mathService.getSession(AuthContext.require(), id), RequestIds.current());
  }

  @GetMapping("/math/sessions")
  public ApiResponse<Map<String, Object>> listMathSessions(
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String date) {
    return ApiResponse.ok(mathService.listSessions(AuthContext.require(), status, date), RequestIds.current());
  }

  @PostMapping("/math/sessions/{id}/turns")
  public ApiResponse<Map<String, Object>> mathTurn(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(mathService.turn(AuthContext.require(), id, body), RequestIds.current());
  }

  @PostMapping("/math/sessions/{id}/unlock")
  public ApiResponse<Map<String, Object>> unlock(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(mathService.unlock(AuthContext.require(), id, body), RequestIds.current());
  }

  @PostMapping("/math/sessions/{id}/variants")
  public ApiResponse<Map<String, Object>> variants(@PathVariable String id) {
    return ApiResponse.ok(mathService.variants(AuthContext.require(), id), RequestIds.current());
  }

  @PostMapping("/math/daily-practice")
  public ApiResponse<Map<String, Object>> dailyPractice() {
    return ApiResponse.ok(mathService.dailyPractice(AuthContext.require()), RequestIds.current());
  }

  @PostMapping("/math/variants/{id}/attempts")
  public ApiResponse<Map<String, Object>> attempt(@PathVariable String id, @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(mathService.attempt(AuthContext.require(), id, body), RequestIds.current());
  }

  @PostMapping("/math/variants/{id}/hint")
  public ApiResponse<Map<String, Object>> hint(@PathVariable String id) {
    return ApiResponse.ok(mathService.hint(AuthContext.require(), id), RequestIds.current());
  }

  @GetMapping("/reports/{date}")
  public ApiResponse<Map<String, Object>> report(@PathVariable String date) {
    return ApiResponse.ok(reportService.report(AuthContext.require(), LocalDate.parse(date)), RequestIds.current());
  }

  @GetMapping("/reports/{date}/math/{id}")
  public ApiResponse<Map<String, Object>> reportMath(@PathVariable String date, @PathVariable String id) {
    return ApiResponse.ok(reportService.mathDetail(AuthContext.require(), LocalDate.parse(date), id), RequestIds.current());
  }

  @GetMapping("/reports/{date}/english/{id}")
  public ApiResponse<Map<String, Object>> reportEnglish(@PathVariable String date, @PathVariable String id) {
    return ApiResponse.ok(reportService.englishDetail(AuthContext.require(), LocalDate.parse(date), id), RequestIds.current());
  }

  @GetMapping("/jobs/{id}")
  public ApiResponse<Map<String, Object>> job(@PathVariable String id) {
    return ApiResponse.ok(jobService.get(AuthContext.require(), id), RequestIds.current());
  }
}
