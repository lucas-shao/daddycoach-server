package me.daddycoach;

import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration
class QueryCountTestConfig {
  @Bean
  static BeanPostProcessor queryCountingDataSource() {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof DataSource dataSource && !(bean instanceof QueryCountingDataSource)) {
          return new QueryCountingDataSource(dataSource);
        }
        return bean;
      }
    };
  }
}
