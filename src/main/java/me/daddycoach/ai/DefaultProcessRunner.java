package me.daddycoach.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public class DefaultProcessRunner implements ProcessRunner {
  @Override
  public ProcessOutcome run(List<String> command, Path workDir, Duration timeout) {
    Process process = null;
    try {
      ProcessBuilder pb = new ProcessBuilder(command);
      pb.directory(workDir.toFile());
      pb.redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()));
      Path stdout = workDir.resolve("stdout.log");
      Path stderr = workDir.resolve("stderr.log");
      pb.redirectOutput(stdout.toFile());
      pb.redirectError(stderr.toFile());
      process = pb.start();
      boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
      if (!finished) {
        destroyGroup(process);
        return new ProcessOutcome(-1, read(stdout), read(stderr), true, null);
      }
      Path last = workDir.resolve("last.json");
      String output = Files.exists(last) ? Files.readString(last) : null;
      return new ProcessOutcome(process.exitValue(), read(stdout), read(stderr), false, output);
    } catch (Exception e) {
      if (process != null) {
        destroyGroup(process);
      }
      return new ProcessOutcome(-1, "", e.getMessage() == null ? "" : e.getMessage(), false, null);
    }
  }

  static void destroyGroup(Process process) {
    try {
      long pid = process.pid();
      new ProcessBuilder("kill", "-TERM", "-" + pid).start().waitFor(1, TimeUnit.SECONDS);
      if (process.isAlive()) {
        Thread.sleep(3000);
      }
      if (process.isAlive()) {
        new ProcessBuilder("kill", "-KILL", "-" + pid).start().waitFor(1, TimeUnit.SECONDS);
        process.destroyForcibly();
      }
    } catch (Exception e) {
      process.destroyForcibly();
    }
  }

  private static String read(Path path) {
    try {
      return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
    } catch (IOException e) {
      return "";
    }
  }
}
