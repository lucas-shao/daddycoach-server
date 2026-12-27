package me.daddycoach.poetry;

import me.daddycoach.checkin.GreetingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(100)
public class DailyPoemCacheRefresh implements ApplicationRunner {
  private static final Logger log = LoggerFactory.getLogger(DailyPoemCacheRefresh.class);
  private final GreetingService greetingService;

  public DailyPoemCacheRefresh(GreetingService greetingService) {
    this.greetingService = greetingService;
  }

  @Override
  public void run(ApplicationArguments args) {
    greetingService.refreshCachedPoems();
    log.info("Daily poem cache refresh completed");
  }
}
