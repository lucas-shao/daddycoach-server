package me.daddycoach.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import me.daddycoach.common.ApiDataMap;
import me.daddycoach.common.Times;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class JacksonConfig {
  @Bean
  Jackson2ObjectMapperBuilderCustomizer shanghaiTimestamps() {
    return builder -> {
      SimpleModule module = new SimpleModule();
      module.addSerializer(Instant.class, new JsonSerializer<>() {
        @Override
        public void serialize(Instant value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
          gen.writeString(Times.format(value));
        }
      });
      module.addSerializer(OffsetDateTime.class, new JsonSerializer<>() {
        @Override
        public void serialize(OffsetDateTime value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
          gen.writeString(Times.format(value.toInstant()));
        }
      });
      registerPgObjectSerializer(module);
      module.addSerializer(ApiDataMap.class, new JsonSerializer<ApiDataMap>() {
        @Override
        public void serialize(ApiDataMap value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
          gen.writeStartObject();
          for (var entry : value.entrySet()) {
            gen.writeFieldName(entry.getKey());
            if (entry.getValue() == null) {
              gen.writeNull();
            } else {
              serializers.defaultSerializeValue(entry.getValue(), gen);
            }
          }
          gen.writeEndObject();
        }
      });
      builder.modulesToInstall(module);
      builder.timeZone(java.util.TimeZone.getTimeZone(Times.SHANGHAI));
    };
  }

  @SuppressWarnings("unchecked")
  private static void registerPgObjectSerializer(SimpleModule module) {
    try {
      Class<Object> pgObject = (Class<Object>) Class.forName("org.postgresql.util.PGobject");
      module.addSerializer(pgObject, new JsonSerializer<>() {
        @Override
        public void serialize(Object value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
          String json = pgJson(value);
          if (json == null) {
            gen.writeNull();
            return;
          }
          ObjectMapper mapper = (ObjectMapper) gen.getCodec();
          JsonNode node = mapper.readTree(json);
          gen.writeTree(node);
        }
      });
    } catch (ClassNotFoundException ignored) {
      // Driver is runtime-scoped; skip when it is absent from the compile/test classpath.
    }
  }

  private static String pgJson(Object value) {
    if (value == null) {
      return null;
    }
    try {
      Object raw = value.getClass().getMethod("getValue").invoke(value);
      return raw == null ? null : String.valueOf(raw);
    } catch (ReflectiveOperationException e) {
      return String.valueOf(value);
    }
  }
}
