package me.daddycoach.checkin;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import me.daddycoach.learning.LearningScope;

final class CheckInIndex {
  private final LocalDate today;
  private final LearningScope learningScope;
  private final List<PlanSpan> plans;
  private final Map<LocalDate, List<PlanItem>> itemsByDate;
  private final Map<String, PlanItem> itemsById;
  private final Set<String> completedTypeDates;
  private final Set<LocalDate> mathDays;
  private final Set<LocalDate> englishDays;
  private final Map<LocalDate, Set<String>> explainedByDate;
  private final Map<LocalDate, CheckInRow> checkIns;

  CheckInIndex(
      LocalDate today,
      LearningScope learningScope,
      List<PlanSpan> plans,
      List<PlanItem> items,
      Set<String> completedTypeDates,
      Set<LocalDate> mathDays,
      Set<LocalDate> englishDays,
      Map<LocalDate, Set<String>> explainedByDate,
      Map<LocalDate, CheckInRow> checkIns) {
    this.today = today;
    this.learningScope = learningScope;
    this.plans = plans;
    this.completedTypeDates = completedTypeDates;
    this.mathDays = mathDays;
    this.englishDays = englishDays;
    this.explainedByDate = explainedByDate;
    this.checkIns = checkIns;
    this.itemsByDate = new LinkedHashMap<>();
    this.itemsById = new HashMap<>();
    for (PlanItem item : items) {
      itemsById.putIfAbsent(item.id(), item);
      if (!visibleOn(item, item.date())) {
        continue;
      }
      List<PlanItem> dayItems = itemsByDate.computeIfAbsent(item.date(), ignored -> new ArrayList<>());
      boolean duplicate = false;
      for (PlanItem existing : dayItems) {
        if (existing.id().equals(item.id())) {
          duplicate = true;
          break;
        }
      }
      if (!duplicate) {
        dayItems.add(item);
      }
    }
  }

  boolean hasPlan(LocalDate date) {
    for (PlanSpan plan : plans) {
      if (!date.isBefore(plan.weekStart()) && !date.isAfter(plan.weekEnd())) {
        return true;
      }
    }
    return false;
  }

  String planId(LocalDate date) {
    for (PlanSpan plan : plans) {
      if (!date.isBefore(plan.weekStart()) && !date.isAfter(plan.weekEnd())) {
        return plan.id();
      }
    }
    return null;
  }

  List<PlanItem> visibleItems(LocalDate date) {
    return itemsByDate.getOrDefault(date, List.of());
  }

  List<String> visibleItemIds(LocalDate date) {
    List<String> ids = new ArrayList<>();
    LinkedHashSet<String> seen = new LinkedHashSet<>();
    for (PlanItem item : visibleItems(date)) {
      if (seen.add(item.id())) {
        ids.add(item.id());
      }
    }
    return ids;
  }

  PlanItem item(String itemId) {
    return itemsById.get(itemId);
  }

  boolean itemCompleted(PlanItem item, LocalDate date) {
    if (learningScope.disabled() && item.learningType()) {
      return false;
    }
    if ("learning".equals(item.metricType())) {
      if ("math".equals(item.code())) {
        return mathDays.contains(date);
      }
      if ("english".equals(item.code())) {
        return englishDays.contains(date);
      }
      return false;
    }
    return completedTypeDates.contains(item.activityTypeId() + "|" + date);
  }

  List<String> completedIds(LocalDate date, List<String> planned) {
    List<String> completed = new ArrayList<>();
    for (String itemId : planned) {
      PlanItem item = itemsById.get(itemId);
      if (item != null && itemCompleted(item, date)) {
        completed.add(itemId);
      }
    }
    return completed;
  }

  List<String> explainedIds(LocalDate date) {
    return new ArrayList<>(explainedByDate.getOrDefault(date, Set.of()));
  }

  CheckInRow checkIn(LocalDate date) {
    return checkIns.get(date);
  }

  DaySnapshot computeDay(LocalDate date, boolean includeStreak) {
    List<String> planned = new ArrayList<>();
    if (hasPlan(date)) {
      planned.addAll(visibleItemIds(date));
    }
    List<String> completed = completedIds(date, planned);
    List<String> explained = explainedIds(date);
    String status;
    if (!hasPlan(date)) {
      status = "unplanned";
    } else if (planned.isEmpty()) {
      status = "rest";
    } else if (completed.size() == planned.size()) {
      status = "completed";
    } else {
      List<String> remaining = planned.stream().filter(id -> !completed.contains(id)).toList();
      boolean allExplained = !remaining.isEmpty() && remaining.stream().allMatch(explained::contains);
      if (allExplained) {
        status = "explained";
      } else if (completed.isEmpty()) {
        status = "pending";
      } else {
        status = "partial";
      }
    }
    int streakDays = includeStreak ? streak(date, status) : 0;
    return new DaySnapshot(planned, completed, explained, status, streakDays);
  }

  int streak(LocalDate date, String todayStatus) {
    int streak = 0;
    LocalDate cursor = date.minusDays(1);
    if ("completed".equals(todayStatus)) {
      streak = 1;
    }
    for (int i = 0; i < 400; i++) {
      String status = computeDay(cursor, false).status();
      if ("completed".equals(status)) {
        streak++;
        cursor = cursor.minusDays(1);
        continue;
      }
      if ("rest".equals(status) || "explained".equals(status)) {
        cursor = cursor.minusDays(1);
        continue;
      }
      break;
    }
    return streak;
  }

  private boolean visibleOn(PlanItem item, LocalDate date) {
    if ("removed".equals(item.status())) {
      return false;
    }
    if (learningScope.disabled()
        && ("learning".equals(item.category()) || "math".equals(item.code()) || "english".equals(item.code()))) {
      return false;
    }
    if (!date.isBefore(today)) {
      return item.typeActive() || "completed".equals(item.status()) || item.locked();
    }
    return true;
  }

  record PlanSpan(String id, LocalDate weekStart, LocalDate weekEnd) {}

  record PlanItem(
      String id,
      LocalDate date,
      String activityTypeId,
      String code,
      String name,
      String iconKey,
      String unit,
      String category,
      String metricType,
      String requirementType,
      String status,
      boolean typeActive,
      boolean locked,
      boolean learningType) {}

  record CheckInRow(int version, java.sql.Timestamp checkedInAt) {}

  record DaySnapshot(List<String> planned, List<String> completed, List<String> explained, String status, int streak) {}
}
