package me.daddycoach.media;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MediaServiceStorageKeyTest {
  @Test
  void rewritesLegacyAudioExtensionsToM4a() {
    assertEquals("fam/abc.m4a", MediaService.rewrittenStorageKey("fam/abc.webm"));
    assertEquals("fam/abc.m4a", MediaService.rewrittenStorageKey("fam/abc.ogg"));
    assertEquals("fam/abc.m4a", MediaService.rewrittenStorageKey("fam/abc.opus"));
    assertEquals("fam/abc", MediaService.rewrittenStorageKey("fam/abc"));
  }
}
