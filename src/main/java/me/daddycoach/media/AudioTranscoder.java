package me.daddycoach.media;

public interface AudioTranscoder {
  boolean available();

  TranscodeResult transcodeToM4a(byte[] input, String sourceMime);

  Integer probeDurationMs(byte[] audio, String mime);

  record TranscodeResult(byte[] bytes, String mime, int durationMs) {}
}
