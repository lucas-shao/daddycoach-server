package me.daddycoach.family;

import java.util.Map;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.security.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class FamilyController {
  private final FamilyService familyService;

  public FamilyController(FamilyService familyService) {
    this.familyService = familyService;
  }

  @GetMapping("/family/bootstrap")
  public ApiResponse<Map<String, Object>> bootstrap() {
    return ApiResponse.ok(familyService.bootstrap(AuthContext.require()), RequestIds.current());
  }

  @GetMapping("/family/settings")
  public ApiResponse<Map<String, Object>> settings() {
    return ApiResponse.ok(familyService.dadSettings(AuthContext.require()), RequestIds.current());
  }

  @PatchMapping("/family/settings")
  public ApiResponse<Map<String, Object>> patch(
      @RequestHeader(value = "X-Parent-Verification", required = false) String token,
      @RequestBody Map<String, Object> body) {
    return ApiResponse.ok(familyService.patchSettings(AuthContext.require(), token, body), RequestIds.current());
  }

  @PostMapping("/family/parent-verification")
  public ApiResponse<Map<String, Object>> verify(@RequestBody Map<String, Object> body) {
    String passphrase = body.get("passphrase") == null ? null : String.valueOf(body.get("passphrase"));
    return ApiResponse.ok(familyService.parentVerification(AuthContext.require(), passphrase), RequestIds.current());
  }

  @PutMapping("/family/privacy-confirmation")
  public ApiResponse<Map<String, Object>> privacy(@RequestBody Map<String, Object> body) {
    boolean confirmed = Boolean.TRUE.equals(body.get("confirmed"));
    return ApiResponse.ok(familyService.confirmPrivacy(AuthContext.require(), confirmed), RequestIds.current());
  }

  @GetMapping("/settings/reminders")
  public ApiResponse<Map<String, Object>> reminders() {
    return ApiResponse.ok(familyService.reminders(AuthContext.require()), RequestIds.current());
  }

  @PutMapping("/settings/reminders")
  public ApiResponse<Map<String, Object>> updateReminders(@RequestBody Map<String, Object> body) {
    return ApiResponse.ok(familyService.updateReminders(AuthContext.require(), body), RequestIds.current());
  }
}
