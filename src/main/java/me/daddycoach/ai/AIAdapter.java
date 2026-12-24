package me.daddycoach.ai;

public interface AIAdapter {
  <T> AIResult<T> run(AITask<T> task);
}
