package me.daddycoach.learning;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LearningScopeTest {
  @Test
  void matchesLearningCollectionRootsAndReportDetails() {
    assertTrue(LearningScope.matchesLearningPath("/api/v1/math"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/math/sessions"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/english"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/english/phrases"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/recognitions"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/daily-challenges"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/learning-records/math/abc"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/reports/2026-12-25/math"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/reports/2026-12-25/math/sid"));
    assertTrue(LearningScope.matchesLearningPath("/api/v1/reports/2026-12-25/english/sid"));
    assertFalse(LearningScope.matchesLearningPath("/api/v1/reports/2026-12-25"));
    assertFalse(LearningScope.matchesLearningPath("/api/v1/home"));
    assertFalse(LearningScope.matchesLearningPath("/api/v1/activity-types"));
  }
}
