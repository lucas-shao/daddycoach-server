package me.daddycoach.poetry;

public record DailyPoem(
    String id,
    String lines,
    String attribution,
    String appreciation,
    String occasion
) {
  public DailyPoem {
    if (id == null || id.isBlank()
        || lines == null || lines.isBlank()
        || attribution == null || attribution.isBlank()
        || appreciation == null || appreciation.isBlank()) {
      throw new IllegalArgumentException("poem fields must be non-empty: " + id);
    }
    if (attribution.length() > 64) {
      throw new IllegalArgumentException("attribution exceeds quote_author length: " + attribution);
    }
  }
}
