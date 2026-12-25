package me.daddycoach.media;

import me.daddycoach.config.DaddyCoachProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class LegacyAudioBackfillRunner implements ApplicationRunner {
  private static final Logger log = LoggerFactory.getLogger(LegacyAudioBackfillRunner.class);

  private final MediaService mediaService;
  private final DaddyCoachProperties props;

  public LegacyAudioBackfillRunner(MediaService mediaService, DaddyCoachProperties props) {
    this.mediaService = mediaService;
    this.props = props;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!props.mediaLegacyAudioBackfillEnabled()) {
      log.info("Legacy audio backfill is disabled");
      return;
    }
    try {
      mediaService.backfillLegacyAudio();
    } catch (Exception e) {
      log.warn("Legacy audio backfill failed without blocking startup: {}", e.getMessage());
    }
  }
}
