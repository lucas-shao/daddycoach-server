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
}
