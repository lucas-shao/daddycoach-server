package me.daddycoach.ai;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public interface ProcessRunner {
  ProcessOutcome run(List<String> command, Path workDir, Duration timeout);

  record ProcessOutcome(int exitCode, String stdout, String stderr, boolean timedOut, String outputFileContents) {}
}
