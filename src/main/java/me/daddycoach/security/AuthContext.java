package me.daddycoach.security;

public final class AuthContext {
  private static final ThreadLocal<AuthPrincipal> HOLDER = new ThreadLocal<>();

  private AuthContext() {}

  public static void set(AuthPrincipal principal) {
    HOLDER.set(principal);
  }

  public static AuthPrincipal get() {
    return HOLDER.get();
  }

  public static AuthPrincipal require() {
    AuthPrincipal p = HOLDER.get();
    if (p == null) {
      throw new IllegalStateException("No auth principal");
    }
    return p;
  }

  public static void clear() {
    HOLDER.remove();
  }
}
