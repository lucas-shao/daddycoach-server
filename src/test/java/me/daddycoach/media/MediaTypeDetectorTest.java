package me.daddycoach.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MediaTypeDetectorTest {
  @Test
  void stripsMimeParametersWhenNormalizing() {
    assertEquals("audio/webm", MediaTypeDetector.normalizeMime("audio/webm;codecs=opus"));
    assertEquals("audio/ogg", MediaTypeDetector.normalizeMime("audio/ogg;codecs=opus"));
    assertEquals("audio/mp4", MediaTypeDetector.normalizeMime("audio/mp4;codecs=mp4a.40.2"));
    assertEquals("audio/mp4", MediaTypeDetector.canonicalAudioMime("audio/m4a"));
    assertEquals("audio/mp4", MediaTypeDetector.canonicalAudioMime("audio/x-m4a"));
    assertEquals("audio/wav", MediaTypeDetector.canonicalAudioMime("audio/x-wav"));
    assertEquals("audio/wav", MediaTypeDetector.canonicalAudioMime("audio/wave"));
  }

  @Test
  void detectsWebmAndOggMagicBytesEvenWhenMimeIsParameterized() {
    byte[] webm = new byte[16];
    webm[0] = 0x1A;
    webm[1] = 0x45;
    webm[2] = (byte) 0xDF;
    webm[3] = (byte) 0xA3;
    MediaTypeDetector.Detected webmDetected = MediaTypeDetector.detect(webm, "audio/webm;codecs=opus");
    assertEquals("audio/webm", webmDetected.mime());
    assertTrue(MediaTypeDetector.needsTranscode(webmDetected));
    assertTrue(MediaTypeDetector.needsTranscodeMime("audio/webm;codecs=opus"));
    assertTrue(MediaTypeDetector.needsTranscodeMime("audio/ogg"));
    assertFalse(MediaTypeDetector.needsTranscodeMime("audio/mp4"));
    assertTrue(MediaTypeDetector.allowed("DAD_NOTE_AUDIO", webmDetected));
    assertTrue(MediaTypeDetector.allowed("DAD_VOICE_CLIP", webmDetected));
    assertTrue(MediaTypeDetector.allowed("ENGLISH_ATTEMPT_RECORDING", webmDetected));
    assertTrue(MediaTypeDetector.allowed("INCOMPLETE_REASON_VOICE", webmDetected));

    byte[] ogg = "OggSxxxxxxxxxxxx".getBytes();
    MediaTypeDetector.Detected oggDetected = MediaTypeDetector.detect(ogg, "application/octet-stream");
    assertEquals("audio/ogg", oggDetected.mime());
    assertTrue(MediaTypeDetector.needsTranscode(oggDetected));
  }

  @Test
  void iosNativeFormatsDoNotNeedTranscode() {
    assertTrue(MediaTypeDetector.iosCompatible("audio/mp4"));
    assertTrue(MediaTypeDetector.iosCompatible("audio/m4a"));
    assertTrue(MediaTypeDetector.iosCompatible("audio/wav"));
    assertTrue(MediaTypeDetector.iosCompatible("audio/aac"));
    assertTrue(MediaTypeDetector.iosCompatible("audio/mpeg"));
    assertFalse(MediaTypeDetector.needsTranscode(new MediaTypeDetector.Detected("audio/mp4", "audio")));
    assertFalse(MediaTypeDetector.needsTranscode(new MediaTypeDetector.Detected("audio/wav", "audio")));
    assertFalse(MediaTypeDetector.needsTranscode(new MediaTypeDetector.Detected("audio/mpeg", "audio")));
    assertFalse(MediaTypeDetector.needsTranscode(new MediaTypeDetector.Detected("audio/aac", "audio")));
  }
}
