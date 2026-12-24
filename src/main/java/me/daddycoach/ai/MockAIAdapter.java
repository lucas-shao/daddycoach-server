package me.daddycoach.ai;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "daddycoach.ai.adapter", havingValue = "mock")
public class MockAIAdapter implements AIAdapter {
  @Override
  public <T> AIResult<T> run(AITask<T> task) {
    return AIResult.degraded(AIFailure.AI_UNAVAILABLE, 1);
  }
}
