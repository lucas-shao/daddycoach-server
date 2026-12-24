package me.daddycoach.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.security.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
  private final AuthService authService;

  public AuthController(AuthService authService) {
    this.authService = authService;
  }

  @GetMapping("/csrf")
  public ApiResponse<Map<String, Object>> csrf(HttpServletResponse response) {
    return ApiResponse.ok(authService.issueAnonymousCsrf(response), RequestIds.current());
  }

  @PostMapping("/login")
  public ApiResponse<Map<String, Object>> login(@RequestBody Map<String, Object> body, HttpServletRequest request, HttpServletResponse response) {
    String passphrase = body.get("passphrase") == null ? null : String.valueOf(body.get("passphrase"));
    return ApiResponse.ok(authService.login(passphrase, request, response), RequestIds.current());
  }

  @GetMapping("/session")
  public ApiResponse<Map<String, Object>> session(HttpServletResponse response) {
    AuthService.requireDad(AuthContext.require());
    Map<String, Object> data = authService.session(AuthContext.require());
    authService.attachSessionCsrfCookie(response, String.valueOf(data.get("csrfToken")));
    return ApiResponse.ok(data, RequestIds.current());
  }

  @PostMapping("/logout")
  public ApiResponse<Object> logout(HttpServletResponse response) {
    authService.logout(AuthContext.require(), response);
    return ApiResponse.ok(null, RequestIds.current());
  }
}
