package me.daddycoach.learning;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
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
    assertFalse(LearningScope.matchesLearningPath("/api/v1/english_daily"));
    assertFalse(LearningScope.matchesLearningPath("/api/v1/english-daily"));
  }

  @Test
  void ordinaryEnglishAndReadingAreNotLearningTypes() {
    LearningScope scope = new LearningScope(null, null);
    assertFalse(scope.isLearningType(Map.of(
        "code", "english_daily", "name", "英语", "category", "interest", "metric_type", "minutes")));
    assertFalse(scope.isLearningType(Map.of(
        "code", "reading", "name", "阅读", "category", "interest", "metric_type", "minutes")));
    assertTrue(scope.isLearningType(Map.of(
        "code", "english", "name", "英文", "category", "learning", "metric_type", "learning")));
    assertTrue(scope.isLearningType(Map.of(
        "code", "math", "name", "数学", "category", "learning", "metric_type", "learning")));
  }

  @Test
  void activeListsHideInactiveTypesWhileHistoricalPlanSqlKeepsThem() {
    me.daddycoach.config.DaddyCoachProperties props = new me.daddycoach.config.DaddyCoachProperties();
    LearningScope scope = new LearningScope(props, null);
    assertTrue(scope.visibleTypeSql("t").contains("is_active = true"));
    assertFalse(scope.historicalTypeSql("t").contains("is_active"));
    assertFalse(scope.visiblePlanItemSql("i", "t").contains("is_active"));
    assertTrue(scope.currentPlanItemSql("i", "t").contains("is_active = true"));
    assertTrue(scope.planItemSqlForDate("i", "t", true).equals(scope.visiblePlanItemSql("i", "t")));
    assertTrue(scope.planItemSqlForDate("i", "t", false).equals(scope.currentPlanItemSql("i", "t")));
  }
}
