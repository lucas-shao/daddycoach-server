package me.daddycoach.device;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.security.AuthContext;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/devices")
public class DeviceController {
  private final DeviceService deviceService;

  public DeviceController(DeviceService deviceService) {
    this.deviceService = deviceService;
  }

  @PostMapping("/pairing-codes")
  public ApiResponse<Map<String, Object>> pairing() {
    return ApiResponse.ok(deviceService.createPairingCode(AuthContext.require()), RequestIds.current());
  }

  @PostMapping("/bind")
  public ApiResponse<Map<String, Object>> bind(@RequestBody Map<String, Object> body, HttpServletRequest request) {
    return ApiResponse.ok(deviceService.bind(
        str(body.get("pairingCode")),
        str(body.get("deviceId")),
        str(body.get("deviceName")),
        AuthService.clientIp(request)), RequestIds.current());
  }

  @GetMapping
  public ApiResponse<Map<String, Object>> list() {
    return ApiResponse.ok(deviceService.list(AuthContext.require()), RequestIds.current());
  }

  @DeleteMapping("/{id}")
  public ApiResponse<Object> revoke(@PathVariable String id) {
    deviceService.revoke(AuthContext.require(), id);
    return ApiResponse.ok(null, RequestIds.current());
  }

  private static String str(Object v) {
    return v == null ? null : String.valueOf(v);
  }
}
