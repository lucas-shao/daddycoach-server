package me.daddycoach.ai;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

public record AITask<T>(
    AITaskType type,
    String promptText,
    List<Path> images,
    Class<T> outputType,
    String schemaJson,
    Instant deadline,
    Priority priority
) {
  public enum Priority { FOREGROUND, BACKGROUND }
}
