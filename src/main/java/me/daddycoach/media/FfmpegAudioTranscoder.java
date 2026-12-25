package me.daddycoach.media;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import me.daddycoach.common.ApiException;
import me.daddycoach.config.DaddyCoachProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class FfmpegAudioTranscoder implements AudioTranscoder {
  private static final Logger log = LoggerFactory.getLogger(FfmpegAudioTranscoder.class);

  private final String ffmpegPath;
  private final String ffprobePath;
  private final Duration timeout;

  @Autowired
  public FfmpegAudioTranscoder(DaddyCoachProperties props) {
    this(props.mediaFfmpegPath(), props.mediaFfprobePath(), Duration.ofSeconds(props.mediaFfmpegTimeoutSeconds()));
  }

  public FfmpegAudioTranscoder(String ffmpegPath, String ffprobePath, Duration timeout) {
    this.ffmpegPath = ffmpegPath == null || ffmpegPath.isBlank() ? "ffmpeg" : ffmpegPath.trim();
    this.ffprobePath = ffprobePath == null || ffprobePath.isBlank() ? "ffprobe" : ffprobePath.trim();
    this.timeout = timeout == null || timeout.isZero() || timeout.isNegative() ? Duration.ofSeconds(30) : timeout;
  }

  @Override
  public boolean available() {
    return binaryAvailable(ffmpegPath);
  }

  @Override
  public TranscodeResult transcodeToM4a(byte[] input, String sourceMime) {
    if (input == null || input.length == 0) {
      throw invalid("录音无效，无法转码");
    }
    if (!available()) {
      log.error("ffmpeg is not available at path={}", ffmpegPath);
      throw unavailable();
    }
    Path workDir = null;
    try {
      workDir = Files.createTempDirectory("daddycoach-audio-");
      Path in = workDir.resolve("input" + extensionFor(sourceMime));
      Path out = workDir.resolve("output.m4a");
      Files.write(in, input);
      List<String> command = List.of(
          ffmpegPath, "-y", "-i", in.toAbsolutePath().toString(),
          "-vn", "-c:a", "aac", "-b:a", "96k", "-ar", "44100", "-ac", "1",
          "-movflags", "+faststart",
          out.toAbsolutePath().toString());
      ProcessOutcome outcome = run(command, workDir);
      if (outcome.timedOut()) {
        log.error("ffmpeg transcode timed out after {} path={}", timeout, ffmpegPath);
        throw failed("录音转码超时，请稍后再试");
      }
      if (outcome.exitCode() != 0 || !Files.isRegularFile(out) || Files.size(out) <= 0) {
        log.warn("ffmpeg transcode failed exit={} stderr={}", outcome.exitCode(), trimLog(outcome.output()));
        throw invalid("录音无法解码或已损坏");
      }
      byte[] bytes = Files.readAllBytes(out);
      if (!Mp4DurationParser.looksLikeMp4(bytes)) {
        log.warn("ffmpeg output is not an MP4/M4A container");
        throw invalid("录音转码结果无效");
      }
      Integer durationMs = probeDurationMs(bytes, "audio/mp4");
      if (durationMs == null || durationMs <= 0) {
        throw invalid("录音时长不符合要求");
      }
      return new TranscodeResult(bytes, "audio/mp4", durationMs);
    } catch (ApiException e) {
      throw e;
    } catch (IOException e) {
      if (isMissingBinary(e)) {
        log.error("ffmpeg executable missing path={}", ffmpegPath, e);
        throw unavailable();
      }
      log.error("ffmpeg transcode I/O failure path={}", ffmpegPath, e);
      throw failed("录音转码失败，请稍后再试");
    } catch (Exception e) {
      log.error("ffmpeg transcode failed path={}", ffmpegPath, e);
      throw failed("录音转码失败，请稍后再试");
    } finally {
      deleteRecursively(workDir);
    }
  }

  @Override
  public Integer probeDurationMs(byte[] audio, String mime) {
    if (audio == null || audio.length == 0) {
      return null;
    }
    Integer probed = probeWithFfprobe(audio, mime);
    if (probed != null) {
      return probed;
    }
    if (Mp4DurationParser.looksLikeMp4(audio) || "audio/mp4".equals(MediaTypeDetector.normalizeMime(mime))) {
      return Mp4DurationParser.durationMs(audio);
    }
    return null;
  }

  private Integer probeWithFfprobe(byte[] audio, String mime) {
    if (!binaryAvailable(ffprobePath)) {
      return null;
    }
    Path workDir = null;
    try {
      workDir = Files.createTempDirectory("daddycoach-probe-");
      Path in = workDir.resolve("probe" + extensionFor(mime));
      Files.write(in, audio);
      List<String> command = List.of(
          ffprobePath, "-v", "error",
          "-show_entries", "format=duration",
          "-of", "default=noprint_wrappers=1:nokey=1",
          in.toAbsolutePath().toString());
      ProcessOutcome outcome = run(command, workDir);
      if (outcome.timedOut() || outcome.exitCode() != 0) {
        log.warn("ffprobe failed exit={} stderr={}", outcome.exitCode(), trimLog(outcome.output()));
        return null;
      }
      String text = outcome.output() == null ? "" : outcome.output().trim();
      if (text.isEmpty() || "N/A".equalsIgnoreCase(text)) {
        return null;
      }
      double seconds = Double.parseDouble(text.split("\\s+")[0]);
      if (!Double.isFinite(seconds) || seconds <= 0) {
        return 0;
      }
      long ms = Math.round(seconds * 1000.0);
      if (ms > Integer.MAX_VALUE) {
        return Integer.MAX_VALUE;
      }
      return (int) ms;
    } catch (Exception e) {
      log.warn("ffprobe duration probe failed path={}", ffprobePath, e);
      return null;
    } finally {
      deleteRecursively(workDir);
    }
  }

  boolean binaryAvailable(String path) {
    if (path == null || path.isBlank()) {
      return false;
    }
    Path asPath = Path.of(path);
    if (path.contains("/") || path.contains("\\")) {
      return Files.isRegularFile(asPath) && Files.isExecutable(asPath);
    }
    try {
      ProcessOutcome outcome = run(List.of(path, "-version"), Path.of(System.getProperty("java.io.tmpdir")));
      return !outcome.timedOut() && outcome.exitCode() == 0;
    } catch (Exception e) {
      log.warn("Unable to execute {} -version: {}", path, e.getMessage());
      return false;
    }
  }

  private ProcessOutcome run(List<String> command, Path workDir) throws IOException, InterruptedException {
    Path stdout = workDir.resolve("stdout.log");
    Path stderr = workDir.resolve("stderr.log");
    ProcessBuilder pb = new ProcessBuilder(new ArrayList<>(command));
    pb.directory(workDir.toFile());
    pb.redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()));
    pb.redirectOutput(stdout.toFile());
    pb.redirectError(stderr.toFile());
    Process process = pb.start();
    boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
    if (!finished) {
      process.destroyForcibly();
      process.waitFor(2, TimeUnit.SECONDS);
      return new ProcessOutcome(-1, read(stdout) + read(stderr), true);
    }
    return new ProcessOutcome(process.exitValue(), read(stdout) + read(stderr), false);
  }

  static String extensionFor(String mime) {
    String normalized = MediaTypeDetector.normalizeMime(mime);
    if (normalized == null) {
      return ".bin";
    }
    return switch (normalized) {
      case "audio/webm" -> ".webm";
      case "audio/ogg" -> ".ogg";
      case "audio/wav", "audio/x-wav", "audio/wave" -> ".wav";
      case "audio/mpeg" -> ".mp3";
      case "audio/aac" -> ".aac";
      case "audio/mp4", "audio/m4a", "audio/x-m4a" -> ".m4a";
      default -> ".bin";
    };
  }

  private static boolean isMissingBinary(IOException e) {
    String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
    return message.contains("no such file") || message.contains("error=2") || message.contains("not found");
  }

  private static String read(Path path) {
    try {
      return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
    } catch (IOException e) {
      return "";
    }
  }

  private static String trimLog(String text) {
    if (text == null) {
      return "";
    }
    String trimmed = text.trim();
    return trimmed.length() > 500 ? trimmed.substring(0, 500) : trimmed;
  }

  private static void deleteRecursively(Path dir) {
    if (dir == null || !Files.exists(dir)) {
      return;
    }
    try (Stream<Path> walk = Files.walk(dir)) {
      walk.sorted(Comparator.reverseOrder()).forEach(path -> {
        try {
          Files.deleteIfExists(path);
        } catch (IOException e) {
          log.warn("Failed to delete temp path {}", path, e);
        }
      });
    } catch (IOException e) {
      log.warn("Failed to clean temp dir {}", dir, e);
    }
  }

  static ApiException unavailable() {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AUDIO_TRANSCODE_UNAVAILABLE", "服务器暂时无法转换这种录音格式");
  }

  static ApiException failed(String message) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AUDIO_TRANSCODE_FAILED", message);
  }

  static ApiException invalid(String message) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AUDIO_INVALID", message);
  }

  private record ProcessOutcome(int exitCode, String output, boolean timedOut) {}
}
