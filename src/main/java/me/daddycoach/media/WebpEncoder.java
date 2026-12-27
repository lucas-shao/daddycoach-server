package me.daddycoach.media;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import me.daddycoach.config.DaddyCoachProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class WebpEncoder {
  private static final Logger log = LoggerFactory.getLogger(WebpEncoder.class);

  private final String cwebpPath;
  private final String ffmpegPath;
  private final int quality;
  private final Duration timeout;

  public WebpEncoder(DaddyCoachProperties props) {
    this.cwebpPath = props.mediaCwebpPath();
    this.ffmpegPath = props.mediaFfmpegPath();
    this.quality = props.mediaWebpQuality();
    this.timeout = Duration.ofSeconds(Math.max(5, props.mediaFfmpegTimeoutSeconds()));
  }

  public boolean available() {
    return binaryAvailable(cwebpPath, "-version") || binaryAvailable(ffmpegPath, "-version");
  }

  public boolean encode(Path source, Path dest, int maxEdgePx) {
    if (source == null || dest == null || !Files.isRegularFile(source)) {
      return false;
    }
    try {
      Files.createDirectories(dest.getParent());
      if (encodeWithCwebp(source, dest, maxEdgePx)) {
        return Files.isRegularFile(dest) && Files.size(dest) > 0;
      }
      if (encodeWithFfmpeg(source, dest, maxEdgePx)) {
        return Files.isRegularFile(dest) && Files.size(dest) > 0;
      }
      return false;
    } catch (Exception e) {
      log.warn("WebP encode failed source={} dest={}: {}", source, dest, e.getMessage());
      try {
        Files.deleteIfExists(dest);
      } catch (IOException ignored) {
      }
      return false;
    }
  }

  private boolean encodeWithCwebp(Path source, Path dest, int maxEdgePx) throws Exception {
    if (!binaryAvailable(cwebpPath, "-version")) {
      return false;
    }
    List<String> command = new ArrayList<>();
    command.add(cwebpPath);
    command.add("-quiet");
    command.add("-q");
    command.add(String.valueOf(quality));
    if (maxEdgePx > 0) {
      int[] dims = DadPhotoVariantService.readDimensions(source);
      command.add("-resize");
      if (dims != null && dims[1] > dims[0]) {
        command.add("0");
        command.add(String.valueOf(maxEdgePx));
      } else {
        command.add(String.valueOf(maxEdgePx));
        command.add("0");
      }
    }
    command.add(source.toAbsolutePath().toString());
    command.add("-o");
    command.add(dest.toAbsolutePath().toString());
    ProcessOutcome outcome = run(command);
    if (outcome.timedOut() || outcome.exitCode() != 0) {
      log.debug("cwebp failed exit={} stderr={}", outcome.exitCode(), trim(outcome.output()));
      Files.deleteIfExists(dest);
      return false;
    }
    return true;
  }

  private boolean encodeWithFfmpeg(Path source, Path dest, int maxEdgePx) throws Exception {
    if (!binaryAvailable(ffmpegPath, "-version")) {
      return false;
    }
    List<String> command = new ArrayList<>();
    command.add(ffmpegPath);
    command.add("-y");
    command.add("-i");
    command.add(source.toAbsolutePath().toString());
    if (maxEdgePx > 0) {
      command.add("-vf");
      command.add("scale='if(gte(iw,ih),min(" + maxEdgePx + ",iw),-1)':'if(gt(ih,iw),min(" + maxEdgePx + ",ih),-1)'");
    }
    command.add("-c:v");
    command.add("libwebp");
    command.add("-quality");
    command.add(String.valueOf(quality));
    command.add("-compression_level");
    command.add("4");
    command.add(dest.toAbsolutePath().toString());
    ProcessOutcome outcome = run(command);
    if (outcome.timedOut() || outcome.exitCode() != 0) {
      log.debug("ffmpeg webp failed exit={} stderr={}", outcome.exitCode(), trim(outcome.output()));
      Files.deleteIfExists(dest);
      return false;
    }
    return true;
  }

  boolean binaryAvailable(String path, String versionFlag) {
    if (path == null || path.isBlank()) {
      return false;
    }
    Path asPath = Path.of(path);
    if (path.contains("/") || path.contains("\\")) {
      return Files.isRegularFile(asPath) && Files.isExecutable(asPath);
    }
    try {
      ProcessOutcome outcome = run(List.of(path, versionFlag));
      return !outcome.timedOut() && outcome.exitCode() == 0;
    } catch (Exception e) {
      return false;
    }
  }

  private ProcessOutcome run(List<String> command) throws IOException, InterruptedException {
    Path workDir = Files.createTempDirectory("daddycoach-webp-");
    Path stdout = workDir.resolve("stdout.log");
    Path stderr = workDir.resolve("stderr.log");
    try {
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
    } finally {
      try {
        Files.deleteIfExists(stdout);
        Files.deleteIfExists(stderr);
        Files.deleteIfExists(workDir);
      } catch (IOException ignored) {
      }
    }
  }

  private static String read(Path path) {
    try {
      return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
    } catch (IOException e) {
      return "";
    }
  }

  private static String trim(String text) {
    if (text == null) {
      return "";
    }
    String trimmed = text.trim();
    return trimmed.length() > 400 ? trimmed.substring(0, 400) : trimmed;
  }

  private record ProcessOutcome(int exitCode, String output, boolean timedOut) {}
}
