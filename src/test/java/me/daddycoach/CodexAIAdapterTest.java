package me.daddycoach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import me.daddycoach.ai.AIFailure;
import me.daddycoach.ai.AIResult;
import me.daddycoach.ai.AIStatus;
import me.daddycoach.ai.AITask;
import me.daddycoach.ai.AITaskType;
import me.daddycoach.ai.CodexAIAdapter;
import me.daddycoach.ai.ProcessRunner;
import me.daddycoach.config.DaddyCoachProperties;
import org.junit.jupiter.api.Test;

class CodexAIAdapterTest {

  @Test
  void timeoutDegradesWithoutRetryLoop() {
    AtomicInteger calls = new AtomicInteger();
    ProcessRunner runner = (command, workDir, timeout) -> {
      calls.incrementAndGet();
      return new ProcessRunner.ProcessOutcome(-1, "", "", true, null);
    };
    CodexAIAdapter adapter = adapter(runner);
    AIResult<Map> result = adapter.run(task());
    assertEquals(AIStatus.DEGRADED, result.status());
    assertEquals(AIFailure.AI_TIMEOUT, result.failure());
    assertEquals(1, calls.get());
  }

  @Test
  void cloudflare403HtmlIsUpstreamBlockedNotAuthExpiry() {
    ProcessRunner runner = (command, workDir, timeout) -> new ProcessRunner.ProcessOutcome(
        1,
        "",
        "<html><body>403 Forbidden cloudflare workspace routing</body></html>",
        false,
        null);
    CodexAIAdapter adapter = adapter(runner);
    AIResult<Map> result = adapter.run(task());
    assertEquals(AIStatus.DEGRADED, result.status());
    assertEquals(AIFailure.AI_UPSTREAM_BLOCKED, result.failure());
  }

  @Test
  void commandUsesNonInteractiveCodexFlags() {
    CodexAIAdapter adapter = adapter((c, w, t) -> new ProcessRunner.ProcessOutcome(0, "", "", false, "{\"ok\":true}"));
    List<String> command = adapter.buildCommand(task(), Path.of("/tmp/schema.json"), Path.of("/tmp/last.json"));
    assertTrue(command.contains("exec"));
    assertTrue(command.contains("--ephemeral"));
    assertTrue(command.contains("--sandbox"));
    assertTrue(command.contains("read-only"));
    assertTrue(command.contains("approval_policy='\"never\"'"));
    assertTrue(command.contains("--output-schema"));
  }

  private CodexAIAdapter adapter(ProcessRunner runner) {
    DaddyCoachProperties props = new DaddyCoachProperties();
    props.getAi().setAdapter("codex");
    props.getAi().setTimeoutSeconds(1);
    props.getAi().setConcurrency(2);
    return new CodexAIAdapter(props, runner, new ObjectMapper());
  }

  private AITask<Map> task() {
    return new AITask<>(AITaskType.DAILY_GREETING, "hello", List.of(), Map.class, "{}", Instant.now().plusSeconds(5), AITask.Priority.FOREGROUND);
  }
}
