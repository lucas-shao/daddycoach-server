package me.daddycoach.health;

import java.util.LinkedHashMap;
import java.util.Map;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class HealthController {
  private final JdbcTemplate jdbc;

  public HealthController(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @GetMapping("/health")
  public ApiResponse<Map<String, Object>> health() {
    String db = "UP";
    try {
      jdbc.queryForObject("SELECT 1", Integer.class);
    } catch (Exception e) {
      db = "DOWN";
    }
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("status", "UP".equals(db) ? "UP" : "DOWN");
    data.put("db", db);
    return ApiResponse.ok(data, RequestIds.current());
  }
}
