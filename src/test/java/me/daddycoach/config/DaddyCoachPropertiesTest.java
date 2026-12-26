package me.daddycoach.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DaddyCoachPropertiesTest {
  @Test
  void playbackUrlDefaultsToRelativePathAndTrimsConfiguredBase() {
    DaddyCoachProperties props = new DaddyCoachProperties();
    assertEquals("/api/v1/media/abc/content?ticket=t", props.playbackUrl("abc", "t"));

    props.getMedia().setPublicBaseUrl("https://daddycoach.me");
    assertEquals("https://daddycoach.me/api/v1/media/abc/content?ticket=t", props.playbackUrl("abc", "t"));

    props.getMedia().setPublicBaseUrl("https://daddycoach.me/");
    assertEquals("https://daddycoach.me/api/v1/media/abc/content?ticket=t", props.playbackUrl("abc", "t"));
  }

  @Test
  void mediaFfmpegPathsFallBackToDefaults() {
    DaddyCoachProperties props = new DaddyCoachProperties();
    assertEquals("ffmpeg", props.mediaFfmpegPath());
    assertEquals("ffprobe", props.mediaFfprobePath());
    props.getMedia().setFfmpegPath("/opt/ffmpeg");
    props.getMedia().setFfprobePath("/opt/ffprobe");
    assertEquals("/opt/ffmpeg", props.mediaFfmpegPath());
    assertEquals("/opt/ffprobe", props.mediaFfprobePath());
  }

  @Test
  void learningFeatureIsDisabledByDefault() {
    DaddyCoachProperties props = new DaddyCoachProperties();
    assertEquals(false, props.learningEnabled());
    props.getFeatures().getLearning().setEnabled(true);
    assertEquals(true, props.learningEnabled());
  }

  @Test
  void legacyAudioBackfillIsEnabledByDefault() {
    DaddyCoachProperties props = new DaddyCoachProperties();
    assertEquals(true, props.mediaLegacyAudioBackfillEnabled());
    props.getMedia().setLegacyAudioBackfillEnabled(false);
    assertEquals(false, props.mediaLegacyAudioBackfillEnabled());
  }
}
