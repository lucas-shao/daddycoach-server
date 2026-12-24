package me.daddycoach.config;

import java.time.Clock;
import me.daddycoach.common.Times;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {
  @Bean
  Clock clock() {
    return Clock.system(Times.SHANGHAI);
  }
}
