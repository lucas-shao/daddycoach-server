package me.daddycoach.config;

import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "daddycoach")
public class DaddyCoachProperties {
  private String timezone = "Asia/Shanghai";
  private String familyName = "我们家";
  private String familyPassphrase = "";
  private String childNickname = "小朋友";
  private boolean cookieSecure = true;
  private String cookieName = "DC_SESSION";
  private String csrfCookieName = "DC_CSRF";
  private int sessionTtlDays = 7;
  private String allowedOrigins = "https://daddycoach.me";
  private String mediaDir = "./media-data";
  private String mediaHmacSecret = "";
  private String publicBaseUrl = "https://daddycoach.me";
  private Media media = new Media();
  private boolean whisperDeployed = false;
  private String ffmpegPath = "ffmpeg";
  private Ai ai = new Ai();
  private int idempotencyTtlHours = 48;
  private int parentVerificationTtlMinutes = 10;
  private int pairingTtlMinutes = 10;
  private int playbackTtlMinutes = 5;
  private int playbackBucketSeconds = 3600;
  private Features features = new Features();
  private Maintenance maintenance = new Maintenance();

  public List<String> allowedOriginList() {
    return Arrays.stream(allowedOrigins.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .toList();
  }

  public String getTimezone() { return timezone; }
  public void setTimezone(String timezone) { this.timezone = timezone; }
  public String getFamilyName() { return familyName; }
  public void setFamilyName(String familyName) { this.familyName = familyName; }
  public String getFamilyPassphrase() { return familyPassphrase; }
  public void setFamilyPassphrase(String familyPassphrase) { this.familyPassphrase = familyPassphrase; }
  public String getChildNickname() { return childNickname; }
  public void setChildNickname(String childNickname) { this.childNickname = childNickname; }
  public boolean isCookieSecure() { return cookieSecure; }
  public void setCookieSecure(boolean cookieSecure) { this.cookieSecure = cookieSecure; }
  public String getCookieName() { return cookieName; }
  public void setCookieName(String cookieName) { this.cookieName = cookieName; }
  public String getCsrfCookieName() { return csrfCookieName; }
  public void setCsrfCookieName(String csrfCookieName) { this.csrfCookieName = csrfCookieName; }
  public int getSessionTtlDays() { return sessionTtlDays; }
  public void setSessionTtlDays(int sessionTtlDays) { this.sessionTtlDays = sessionTtlDays; }
  public String getAllowedOrigins() { return allowedOrigins; }
  public void setAllowedOrigins(String allowedOrigins) { this.allowedOrigins = allowedOrigins; }
  public String getMediaDir() { return mediaDir; }
  public void setMediaDir(String mediaDir) { this.mediaDir = mediaDir; }
  public String getMediaHmacSecret() { return mediaHmacSecret; }
  public void setMediaHmacSecret(String mediaHmacSecret) { this.mediaHmacSecret = mediaHmacSecret; }
  public String getPublicBaseUrl() { return publicBaseUrl; }
  public void setPublicBaseUrl(String publicBaseUrl) { this.publicBaseUrl = publicBaseUrl; }
  public Media getMedia() { return media; }
  public void setMedia(Media media) { this.media = media; }

  public String mediaPublicBaseUrl() {
    if (media == null || media.getPublicBaseUrl() == null) {
      return "";
    }
    return media.getPublicBaseUrl().trim();
  }

  public String mediaFfmpegPath() {
    if (media != null && media.getFfmpegPath() != null && !media.getFfmpegPath().isBlank()) {
      return media.getFfmpegPath().trim();
    }
    if (ffmpegPath != null && !ffmpegPath.isBlank()) {
      return ffmpegPath.trim();
    }
    return "ffmpeg";
  }

  public String mediaFfprobePath() {
    if (media != null && media.getFfprobePath() != null && !media.getFfprobePath().isBlank()) {
      return media.getFfprobePath().trim();
    }
    return "ffprobe";
  }

  public int mediaFfmpegTimeoutSeconds() {
    if (media != null && media.getFfmpegTimeoutSeconds() > 0) {
      return media.getFfmpegTimeoutSeconds();
    }
    return 30;
  }

  public String mediaCwebpPath() {
    if (media != null && media.getCwebpPath() != null && !media.getCwebpPath().isBlank()) {
      return media.getCwebpPath().trim();
    }
    return "cwebp";
  }

  public int mediaWebpQuality() {
    if (media != null && media.getWebpQuality() > 0 && media.getWebpQuality() <= 100) {
      return media.getWebpQuality();
    }
    return 80;
  }

  public String playbackUrl(String mediaId, String ticket) {
    String path = "/api/v1/media/" + mediaId + "/content?ticket=" + ticket;
    String base = mediaPublicBaseUrl();
    if (base.isEmpty()) {
      return path;
    }
    while (base.endsWith("/")) {
      base = base.substring(0, base.length() - 1);
    }
    return base + path;
  }

  public boolean isWhisperDeployed() { return whisperDeployed; }
  public void setWhisperDeployed(boolean whisperDeployed) { this.whisperDeployed = whisperDeployed; }
  public String getFfmpegPath() { return ffmpegPath; }
  public void setFfmpegPath(String ffmpegPath) { this.ffmpegPath = ffmpegPath; }
  public Ai getAi() { return ai; }
  public void setAi(Ai ai) { this.ai = ai; }
  public int getIdempotencyTtlHours() { return idempotencyTtlHours; }
  public void setIdempotencyTtlHours(int idempotencyTtlHours) { this.idempotencyTtlHours = idempotencyTtlHours; }
  public int getParentVerificationTtlMinutes() { return parentVerificationTtlMinutes; }
  public void setParentVerificationTtlMinutes(int parentVerificationTtlMinutes) { this.parentVerificationTtlMinutes = parentVerificationTtlMinutes; }
  public int getPairingTtlMinutes() { return pairingTtlMinutes; }
  public void setPairingTtlMinutes(int pairingTtlMinutes) { this.pairingTtlMinutes = pairingTtlMinutes; }
  public int getPlaybackTtlMinutes() { return playbackTtlMinutes; }
  public void setPlaybackTtlMinutes(int playbackTtlMinutes) { this.playbackTtlMinutes = playbackTtlMinutes; }
  public int getPlaybackBucketSeconds() { return playbackBucketSeconds; }
  public void setPlaybackBucketSeconds(int playbackBucketSeconds) { this.playbackBucketSeconds = playbackBucketSeconds; }
  public Features getFeatures() { return features; }
  public void setFeatures(Features features) { this.features = features; }
  public Maintenance getMaintenance() { return maintenance; }
  public void setMaintenance(Maintenance maintenance) { this.maintenance = maintenance; }

  public boolean learningEnabled() {
    return features != null && features.getLearning() != null && features.getLearning().isEnabled();
  }

  public boolean maintenanceEnabled() {
    return maintenance != null && maintenance.isEnabled();
  }

  public static class Features {
    private Learning learning = new Learning();
    public Learning getLearning() { return learning; }
    public void setLearning(Learning learning) { this.learning = learning; }
  }

  public static class Learning {
    private boolean enabled = false;
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
  }

  public static class Maintenance {
    private boolean enabled = false;
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
  }

  public static class Media {
    private String publicBaseUrl = "";
    private String ffmpegPath = "";
    private String ffprobePath = "ffprobe";
    private String cwebpPath = "cwebp";
    private int webpQuality = 80;
    private int ffmpegTimeoutSeconds = 30;
    private boolean legacyAudioBackfillEnabled = true;
    public String getPublicBaseUrl() { return publicBaseUrl; }
    public void setPublicBaseUrl(String publicBaseUrl) { this.publicBaseUrl = publicBaseUrl; }
    public String getFfmpegPath() { return ffmpegPath; }
    public void setFfmpegPath(String ffmpegPath) { this.ffmpegPath = ffmpegPath; }
    public String getFfprobePath() { return ffprobePath; }
    public void setFfprobePath(String ffprobePath) { this.ffprobePath = ffprobePath; }
    public int getFfmpegTimeoutSeconds() { return ffmpegTimeoutSeconds; }
    public void setFfmpegTimeoutSeconds(int ffmpegTimeoutSeconds) { this.ffmpegTimeoutSeconds = ffmpegTimeoutSeconds; }
    public String getCwebpPath() { return cwebpPath; }
    public void setCwebpPath(String cwebpPath) { this.cwebpPath = cwebpPath; }
    public int getWebpQuality() { return webpQuality; }
    public void setWebpQuality(int webpQuality) { this.webpQuality = webpQuality; }
    public boolean isLegacyAudioBackfillEnabled() { return legacyAudioBackfillEnabled; }
    public void setLegacyAudioBackfillEnabled(boolean legacyAudioBackfillEnabled) {
      this.legacyAudioBackfillEnabled = legacyAudioBackfillEnabled;
    }
  }

  public boolean mediaLegacyAudioBackfillEnabled() {
    return media == null || media.isLegacyAudioBackfillEnabled();
  }

  public static class Ai {
    private String adapter = "codex";
    private String codexBinary = "codex";
    private int concurrency = 2;
    private int timeoutSeconds = 30;
    private String schemaDir = "./schemas";
    public String getAdapter() { return adapter; }
    public void setAdapter(String adapter) { this.adapter = adapter; }
    public String getCodexBinary() { return codexBinary; }
    public void setCodexBinary(String codexBinary) { this.codexBinary = codexBinary; }
    public int getConcurrency() { return concurrency; }
    public void setConcurrency(int concurrency) { this.concurrency = concurrency; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
    public String getSchemaDir() { return schemaDir; }
    public void setSchemaDir(String schemaDir) { this.schemaDir = schemaDir; }
  }
}
