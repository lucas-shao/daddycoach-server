package me.daddycoach.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import me.daddycoach.auth.AuthService;
import me.daddycoach.common.ApiException;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.security.AuthContext;
import me.daddycoach.security.AuthPrincipal;
import me.daddycoach.config.DaddyCoachProperties;
import me.daddycoach.security.RateLimiter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthFilter extends OncePerRequestFilter {
  private final AuthService authService;
  private final RateLimiter rateLimiter;
  private final ObjectMapper mapper;
  private final DaddyCoachProperties props;

  public AuthFilter(AuthService authService, RateLimiter rateLimiter, ObjectMapper mapper, DaddyCoachProperties props) {
    this.authService = authService;
    this.rateLimiter = rateLimiter;
    this.mapper = mapper;
    this.props = props;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String path = request.getRequestURI();
    if (!path.startsWith("/api/v1/")) {
      filterChain.doFilter(request, response);
      return;
    }
    try {
      AuthPrincipal principal = resolve(request, path);
      AuthContext.set(principal);
      if (principal.isDad() || principal.isDevice()) {
        rateLimiter.check("principal:" + principal.principalId(), 120, 60);
      }
      if (principal.isDad()) {
        authService.validateDadCsrf(request, principal);
      }
      filterChain.doFilter(request, response);
    } catch (ApiException ex) {
      writeError(response, ex);
    } finally {
      AuthContext.clear();
    }
  }

  private AuthPrincipal resolve(HttpServletRequest request, String path) {
    if (isPublic(request, path)) {
      try {
        return authService.authenticate(request);
      } catch (ApiException ex) {
        return new AuthPrincipal(AuthPrincipal.Kind.ANONYMOUS, null, null, AuthService.ANON_PRINCIPAL, null, null);
      }
    }
    AuthPrincipal principal = authService.authenticate(request);
    if (principal.kind() == AuthPrincipal.Kind.ANONYMOUS) {
      throw ApiException.unauthenticated();
    }
    return principal;
  }

  private boolean isPublic(HttpServletRequest request, String path) {
    String method = request.getMethod();
    if ("GET".equals(method) && "/api/v1/health".equals(path)) {
      return true;
    }
    if ("POST".equals(method) && "/api/v1/local/seed".equals(path)) {
      return true;
    }
    if ("POST".equals(method) && "/api/v1/local/recompute-check-in".equals(path) && props.maintenanceEnabled()) {
      return true;
    }
    if ("GET".equals(method) && "/api/v1/auth/csrf".equals(path)) {
      return true;
    }
    if ("POST".equals(method) && "/api/v1/auth/login".equals(path)) {
      return true;
    }
    if ("POST".equals(method) && "/api/v1/devices/bind".equals(path)) {
      return true;
    }
    if ("GET".equals(method) && path.startsWith("/api/v1/media/") && path.endsWith("/content")) {
      return true;
    }
    return false;
  }

  private void writeError(HttpServletResponse response, ApiException ex) throws IOException {
    response.setStatus(ex.getStatus().value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    if (ex.getRetryAfterSeconds() != null) {
      response.setHeader("Retry-After", String.valueOf(ex.getRetryAfterSeconds()));
    }
    mapper.writeValue(response.getOutputStream(),
        ApiResponse.fail(ex.getCode(), ex.getMessage(), ex.getData(), RequestIds.current(), ex.getErrors()));
  }
}
