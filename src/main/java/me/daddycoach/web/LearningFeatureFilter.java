package me.daddycoach.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.learning.LearningScope;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 25)
public class LearningFeatureFilter extends OncePerRequestFilter {
  private final LearningScope learningScope;
  private final ObjectMapper mapper;

  public LearningFeatureFilter(LearningScope learningScope, ObjectMapper mapper) {
    this.learningScope = learningScope;
    this.mapper = mapper;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    if (learningScope.disabled() && LearningScope.matchesLearningPath(request.getRequestURI())) {
      ApiException ex = ApiException.featureDisabled();
      response.setStatus(ex.getStatus().value());
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      mapper.writeValue(response.getOutputStream(),
          ApiResponse.fail(ex.getCode(), ex.getMessage(), ex.getData(), RequestIds.current(), ex.getErrors()));
      return;
    }
    filterChain.doFilter(request, response);
  }
}
