package me.daddycoach.media;

import java.nio.file.Files;
import java.nio.file.Path;

public final class AudioFixture {
  private AudioFixture() {}

  public static boolean ffmpegAvailable() {
    return binaryOk("ffmpeg") && binaryOk("ffprobe");
  }

  public static byte[] webmOpus(int durationMs) throws Exception {
    return encode(durationMs, "-c:a", "libopus", "-f", "webm", "sample.webm");
  }

  public static byte[] oggOpus(int durationMs) throws Exception {
    return encode(durationMs, "-c:a", "libopus", "sample.ogg");
  }

  public static byte[] m4a(int durationMs) throws Exception {
    return encode(durationMs, "-c:a", "aac", "-b:a", "96k", "sample.m4a");
  }

  public static byte[] wav(int durationMs) throws Exception {
    return encode(durationMs, "-c:a", "pcm_s16le", "sample.wav");
  }

  public static byte[] mp3(int durationMs) throws Exception {
    return encode(durationMs, "-c:a", "libmp3lame", "sample.mp3");
  }

  public static byte[] aac(int durationMs) throws Exception {
    return encode(durationMs, "-c:a", "aac", "-f", "adts", "sample.aac");
  }

  public static byte[] silentOrZeroWebm() {
    byte[] bytes = new byte[48];
    bytes[0] = 0x1A;
    bytes[1] = 0x45;
    bytes[2] = (byte) 0xDF;
    bytes[3] = (byte) 0xA3;
    return bytes;
  }

  private static byte[] encode(int durationMs, String... outputArgs) throws Exception {
    Path dir = Files.createTempDirectory("daddycoach-fixture-");
    try {
      double seconds = Math.max(durationMs, 1) / 1000.0;
      Path out = dir.resolve(outputArgs[outputArgs.length - 1]);
      String[] command = new String[6 + outputArgs.length];
      command[0] = "ffmpeg";
      command[1] = "-y";
      command[2] = "-f";
      command[3] = "lavfi";
      command[4] = "-i";
      command[5] = "sine=frequency=440:duration=" + seconds;
      System.arraycopy(outputArgs, 0, command, 6, outputArgs.length - 1);
      command[command.length - 1] = out.toString();
      Process process = new ProcessBuilder(command)
          .directory(dir.toFile())
          .redirectOutput(ProcessBuilder.Redirect.DISCARD)
          .redirectError(ProcessBuilder.Redirect.DISCARD)
          .start();
      if (process.waitFor() != 0) {
        throw new IllegalStateException("ffmpeg fixture generation failed");
      }
      return Files.readAllBytes(out);
    } finally {
      try (var walk = Files.walk(dir)) {
        walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
          try {
            Files.deleteIfExists(path);
          } catch (Exception ignored) {
          }
        });
      }
    }
  }

  private static boolean binaryOk(String name) {
    try {
      Process process = new ProcessBuilder(name, "-version").start();
      return process.waitFor() == 0;
    } catch (Exception e) {
      return false;
    }
  }
}
