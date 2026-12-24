package me.daddycoach.seed;

import java.util.Map;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/local")
@ConditionalOnProperty(name = "daddycoach.seed-enabled", havingValue = "true")
public class LocalSeedController {
  private final LocalSeedService seedService;

  public LocalSeedController(LocalSeedService seedService) {
    this.seedService = seedService;
  }

  @PostMapping("/seed")
  public ApiResponse<Map<String, Object>> seed() {
    return ApiResponse.ok(seedService.seed(), RequestIds.current());
  }
}
