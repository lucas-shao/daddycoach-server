package me.daddycoach.security;

public record AuthPrincipal(
    Kind kind,
    String familyId,
    String childId,
    String principalId,
    String deviceBindingId,
    String sessionId
) {
  public enum Kind { DAD, DEVICE, ANONYMOUS, PAIRING }

  public boolean isDad() { return kind == Kind.DAD; }
  public boolean isDevice() { return kind == Kind.DEVICE; }
  public String idempotencyType() {
    return isDevice() ? "device" : "dad";
  }
}
