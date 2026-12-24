package me.daddycoach.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.time.Instant;
import java.time.OffsetDateTime;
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
      builder.modulesToInstall(module);
      builder.timeZone(java.util.TimeZone.getTimeZone(Times.SHANGHAI));
    };
  }
}
