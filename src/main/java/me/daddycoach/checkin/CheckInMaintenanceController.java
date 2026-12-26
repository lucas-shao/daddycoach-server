package me.daddycoach.checkin;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/local")
@ConditionalOnProperty(name = "daddycoach.maintenance.enabled", havingValue = "true")
public class CheckInMaintenanceController {
  private final CheckInService checkInService;
  private final AuthService authService;

  public CheckInMaintenanceController(CheckInService checkInService, AuthService authService) {
    this.checkInService = checkInService;
    this.authService = authService;
  }

  @PostMapping("/recompute-check-in")
  public ApiResponse<Map<String, Object>> recompute(@RequestParam String date) {
    LocalDate businessDate = LocalDate.parse(date);
    Map<String, Object> view = checkInService.recompute(authService.childId(), businessDate);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("businessDate", businessDate.toString());
    data.put("checkIn", view);
    return ApiResponse.ok(data, RequestIds.current());
  }
}
