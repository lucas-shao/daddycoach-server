package me.daddycoach.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import me.daddycoach.config.DaddyCoachProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "daddycoach.ai.adapter", havingValue = "codex", matchIfMissing = true)
public class CodexAIAdapter implements AIAdapter {
  private final DaddyCoachProperties props;
  private final ProcessRunner runner;
  private final ObjectMapper mapper;
  private final Semaphore semaphore;

  public CodexAIAdapter(DaddyCoachProperties props, ProcessRunner runner, ObjectMapper mapper) {
    this.props = props;
    this.runner = runner;
    this.mapper = mapper;
    this.semaphore = new Semaphore(Math.max(1, props.getAi().getConcurrency()));
  }

  @Override
  public <T> AIResult<T> run(AITask<T> task) {
    Instant start = Instant.now();
    boolean acquired = false;
    Path workDir = null;
    try {
      acquired = semaphore.tryAcquire();
      if (!acquired) {
        return AIResult.degraded(AIFailure.AI_UNAVAILABLE, elapsed(start));
      }
      Duration timeout = remaining(task, start);
      if (timeout.isZero() || timeout.isNegative()) {
        return AIResult.degraded(AIFailure.AI_TIMEOUT, elapsed(start));
      }
      workDir = Files.createTempDirectory("daddycoach-codex-");
      Path schema = workDir.resolve("schema.json");
      Files.writeString(schema, task.schemaJson() == null ? "{}" : task.schemaJson());
      Path output = workDir.resolve("last.json");
      List<String> command = buildCommand(task, schema, output);
      ProcessRunner.ProcessOutcome outcome = runner.run(command, workDir, timeout);
      if (outcome.timedOut()) {
        return AIResult.degraded(AIFailure.AI_TIMEOUT, elapsed(start));
      }
      AIFailure classified = classify(outcome);
      if (classified != null) {
        return AIResult.degraded(classified, elapsed(start));
      }
      String json = outcome.outputFileContents();
      if (json == null || json.isBlank()) {
        return AIResult.degraded(AIFailure.AI_INVALID_OUTPUT, elapsed(start));
      }
      T value = mapper.readValue(json, task.outputType());
      return AIResult.ok(value, elapsed(start));
    } catch (Exception e) {
      return AIResult.degraded(AIFailure.AI_INVALID_OUTPUT, elapsed(start));
    } finally {
      if (acquired) {
        semaphore.release();
      }
      deleteQuietly(workDir);
    }
  }

  public List<String> buildCommand(AITask<?> task, Path schema, Path output) {
    List<String> command = new ArrayList<>();
    command.add(props.getAi().getCodexBinary());
    command.add("exec");
    command.add("--skip-git-repo-check");
    command.add("--ephemeral");
    command.add("--sandbox");
    command.add("read-only");
    command.add("-c");
    command.add("approval_policy='\"never\"'");
    command.add("--output-schema");
    command.add(schema.toAbsolutePath().toString());
    command.add("-o");
    command.add(output.toAbsolutePath().toString());
    if (task.images() != null) {
      for (Path image : task.images()) {
        command.add("-i");
        command.add(image.toAbsolutePath().toString());
      }
    }
    String prompt = task.promptText() == null ? "" : task.promptText();
    if (task.type() == AITaskType.DAILY_GREETING) {
      prompt = me.daddycoach.checkin.GreetingCopy.restrictedPrompt(prompt);
    }
    command.add(prompt);
    return command;
  }

  public AIFailure classify(ProcessRunner.ProcessOutcome outcome) {
    String combined = ((outcome.stdout() == null ? "" : outcome.stdout()) + "\n"
        + (outcome.stderr() == null ? "" : outcome.stderr()) + "\n"
        + (outcome.outputFileContents() == null ? "" : outcome.outputFileContents()));
    String lower = combined.toLowerCase(Locale.ROOT);
    boolean html = lower.contains("<html") || lower.contains("<!doctype html");
    boolean forbidden = lower.contains("403") && (lower.contains("forbidden") || html);
    boolean cloudflare = lower.contains("cloudflare") || lower.contains("cf-ray") || lower.contains("workspace routing");
    if ((html && forbidden) || (forbidden && cloudflare) || lower.contains("ai_upstream_blocked")) {
      return AIFailure.AI_UPSTREAM_BLOCKED;
    }
    if (lower.contains("login") && (lower.contains("expired") || lower.contains("required") || lower.contains("unauthorized"))) {
      return AIFailure.AI_LOGIN_REQUIRED;
    }
    if (lower.contains("quota") || lower.contains("rate limit") || lower.contains("subscription")) {
      return AIFailure.AI_QUOTA_REACHED;
    }
    if (outcome.exitCode() != 0) {
      return AIFailure.AI_UNAVAILABLE;
    }
    return null;
  }

  private Duration remaining(AITask<?> task, Instant start) {
    Duration configured = Duration.ofSeconds(props.getAi().getTimeoutSeconds());
    if (task.deadline() == null) {
      return configured;
    }
    Duration untilDeadline = Duration.between(start, task.deadline());
    return untilDeadline.compareTo(configured) < 0 ? untilDeadline : configured;
  }

  private long elapsed(Instant start) {
    return Duration.between(start, Instant.now()).toMillis();
  }

  private void deleteQuietly(Path dir) {
    if (dir == null) {
      return;
    }
    try (var walk = Files.walk(dir)) {
      walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
      });
    } catch (Exception ignored) {
    }
  }
}
