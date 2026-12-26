package me.daddycoach.common;

import java.util.LinkedHashMap;
import java.util.Map;

/** Map that serializes explicit JSON nulls even when the global inclusion is NON_NULL. */
public class ApiDataMap extends LinkedHashMap<String, Object> {
  public ApiDataMap() {}

  public ApiDataMap(Map<String, Object> source) {
    super(source);
  }
}
