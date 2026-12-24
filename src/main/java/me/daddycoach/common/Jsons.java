package me.daddycoach.common;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class Jsons {
  private final ObjectMapper mapper;

  public Jsons(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  public String write(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public <T> T read(String json, Class<T> type) {
    try {
      return mapper.readValue(json, type);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public List<String> stringList(String json) {
    return stringList((Object) json);
  }

  public List<String> stringList(Object raw) {
    String json = jsonText(raw);
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      return mapper.readValue(json, new TypeReference<List<String>>() {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public Map<String, Object> map(String json) {
    return map((Object) json);
  }

  public Map<String, Object> map(Object raw) {
    String json = jsonText(raw);
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    try {
      return mapper.readValue(json, new TypeReference<Map<String, Object>>() {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public Object parse(Object raw) {
    if (raw == null) {
      return null;
    }
    if (raw instanceof Map<?, ?> || raw instanceof List<?>) {
      return raw;
    }
    String json = jsonText(raw);
    if (json == null || json.isBlank() || "null".equals(json)) {
      return null;
    }
    try {
      return mapper.readValue(json, Object.class);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public List<Object> list(Object raw) {
    if (raw == null) {
      return List.of();
    }
    if (raw instanceof List<?> list) {
      @SuppressWarnings("unchecked")
      List<Object> cast = (List<Object>) list;
      return cast;
    }
    String json = jsonText(raw);
    if (json == null || json.isBlank() || "null".equals(json)) {
      return List.of();
    }
    try {
      return mapper.readValue(json, new TypeReference<List<Object>>() {});
    } catch (Exception e) {
      return List.of();
    }
  }

  public String jsonText(Object raw) {
    if (raw == null) {
      return null;
    }
    if (raw instanceof String s) {
      return s;
    }
    try {
      Object value = raw.getClass().getMethod("getValue").invoke(raw);
      return value == null ? null : String.valueOf(value);
    } catch (ReflectiveOperationException ignored) {
      return String.valueOf(raw);
    }
  }

  public ObjectMapper mapper() {
    return mapper;
  }
}
