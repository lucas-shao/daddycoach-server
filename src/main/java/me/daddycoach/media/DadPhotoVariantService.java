package me.daddycoach.media;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import jakarta.servlet.http.HttpServletRequest;
import me.daddycoach.config.DaddyCoachProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class DadPhotoVariantService {
  private static final Logger log = LoggerFactory.getLogger(DadPhotoVariantService.class);

  public static final int THUMB_PX = 256;
  public static final int AVATAR_PX = 512;
  public static final int DISPLAY_PX = 1024;

  private final JdbcTemplate jdbc;
  private final DaddyCoachProperties props;
  private final WebpEncoder encoder;
  private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

  public DadPhotoVariantService(JdbcTemplate jdbc, DaddyCoachProperties props, WebpEncoder encoder) {
    this.jdbc = jdbc;
    this.props = props;
    this.encoder = encoder;
  }

  public record ServedMedia(Path path, String contentType, String variantKey) {}

  public ServedMedia resolve(Map<String, Object> media, Path original, HttpServletRequest request) {
    String originalType = String.valueOf(media.get("media_type"));
    String purpose = String.valueOf(media.get("purpose"));
    if (!"DAD_PHOTO".equals(purpose) || original == null || !Files.isRegularFile(original)) {
      return new ServedMedia(original, originalType, "original");
    }
    if (wantsOriginal(request) || acceptRejectsWebp(request == null ? null : request.getHeader("Accept"))) {
      return new ServedMedia(original, originalType, "original");
    }
    String variant = requestedVariant(request);
    int maxEdge = edgeFor(variant, sceneOf(String.valueOf(media.get("id"))));
    String variantKey = variantKey(variant, maxEdge);
    try {
      Path webp = ensureVariant(String.valueOf(media.get("id")), original, variantKey, maxEdge);
      if (webp != null && Files.isRegularFile(webp) && Files.size(webp) > 0) {
        return new ServedMedia(webp, "image/webp", variantKey);
      }
      log.warn("WebP variant unavailable, serving original dad photo mediaId={}", media.get("id"));
    } catch (Exception e) {
      log.warn("Falling back to original dad photo mediaId={}: {}", media.get("id"), e.getMessage());
    }
    return new ServedMedia(original, originalType, "original");
  }

  public void deleteVariants(String mediaId) {
    if (mediaId == null || mediaId.isBlank()) {
      return;
    }
    Path dir = variantDir(mediaId);
    if (!Files.isDirectory(dir)) {
      return;
    }
    try (var walk = Files.walk(dir)) {
      walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
        try {
          Files.deleteIfExists(path);
        } catch (Exception ignored) {
        }
      });
    } catch (Exception e) {
      log.debug("Failed to delete photo variants mediaId={}: {}", mediaId, e.getMessage());
    }
  }

  Path ensureVariant(String mediaId, Path original, String variantKey, int maxEdge) throws Exception {
    Path dest = variantPath(mediaId, original, variantKey);
    if (isFresh(dest, original)) {
      return dest;
    }
    Object lock = locks.computeIfAbsent(mediaId + ":" + variantKey, key -> new Object());
    synchronized (lock) {
      if (isFresh(dest, original)) {
        return dest;
      }
      Files.createDirectories(dest.getParent());
      Path tmp = dest.resolveSibling(dest.getFileName() + ".tmp-" + UUID.randomUUID());
      try {
        int target = maxEdge;
        int[] dims = readDimensions(original);
        if (dims != null && dims[0] > 0 && dims[0] <= maxEdge && dims[1] <= maxEdge) {
          target = 0;
        }
        if (!encoder.encode(original, tmp, target)) {
          return null;
        }
        try {
          Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
          Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        }
        return dest;
      } finally {
        Files.deleteIfExists(tmp);
      }
    }
  }

  static boolean wantsOriginal(HttpServletRequest request) {
    if (request == null) {
      return false;
    }
    String raw = request.getParameter("raw");
    if (raw != null && (raw.equals("1") || raw.equalsIgnoreCase("true") || raw.equalsIgnoreCase("yes"))) {
      return true;
    }
    String variant = request.getParameter("variant");
    return variant != null && "original".equalsIgnoreCase(variant.trim());
  }

  static String requestedVariant(HttpServletRequest request) {
    if (request == null) {
      return null;
    }
    String variant = request.getParameter("variant");
    return variant == null || variant.isBlank() ? null : variant.trim().toLowerCase(Locale.ROOT);
  }

  static int edgeFor(String variant, String scene) {
    if (variant != null) {
      return switch (variant) {
        case "thumb" -> THUMB_PX;
        case "avatar" -> AVATAR_PX;
        case "display" -> DISPLAY_PX;
        default -> defaultEdge(scene);
      };
    }
    return defaultEdge(scene);
  }

  static int defaultEdge(String scene) {
    if ("pb_celebration".equals(scene)) {
      return DISPLAY_PX;
    }
    return AVATAR_PX;
  }

  static String variantKey(String variant, int maxEdge) {
    if (variant != null && List.of("thumb", "avatar", "display").contains(variant)) {
      return variant;
    }
    return maxEdge <= THUMB_PX ? "thumb" : maxEdge <= AVATAR_PX ? "avatar" : "display";
  }

  static boolean acceptRejectsWebp(String accept) {
    if (accept == null || accept.isBlank()) {
      return false;
    }
    boolean sawSpecific = false;
    boolean webpAllowed = false;
    boolean wildcard = false;
    for (String part : accept.split(",")) {
      String item = part.trim().toLowerCase(Locale.ROOT);
      if (item.isEmpty()) {
        continue;
      }
      String type = item;
      double q = 1.0;
      int semi = item.indexOf(';');
      if (semi >= 0) {
        type = item.substring(0, semi).trim();
        String params = item.substring(semi + 1);
        for (String param : params.split(";")) {
          String p = param.trim();
          if (p.startsWith("q=")) {
            try {
              q = Double.parseDouble(p.substring(2).trim());
            } catch (NumberFormatException ignored) {
              q = 1.0;
            }
          }
        }
      }
      if (q <= 0) {
        if ("image/webp".equals(type)) {
          return true;
        }
        continue;
      }
      if ("*/*".equals(type) || "image/*".equals(type)) {
        wildcard = true;
      } else if ("image/webp".equals(type)) {
        webpAllowed = true;
      } else if (type.startsWith("image/")) {
        sawSpecific = true;
      }
    }
    if (webpAllowed || wildcard) {
      return false;
    }
    return sawSpecific;
  }

  private String sceneOf(String mediaId) {
    List<Map<String, Object>> rows = jdbc.queryForList(
        """
        SELECT scene FROM dad_photo_asset
        WHERE media_id = ? AND is_active = true
        ORDER BY CASE scene WHEN 'avatar' THEN 0 ELSE 1 END
        LIMIT 1
        """,
        mediaId);
    if (rows.isEmpty() || rows.getFirst().get("scene") == null) {
      return null;
    }
    return String.valueOf(rows.getFirst().get("scene"));
  }

  private Path variantDir(String mediaId) {
    return mediaRoot().resolve(".variants").resolve(mediaId).normalize();
  }

  private Path variantPath(String mediaId, Path original, String variantKey) throws Exception {
    long size = Files.size(original);
    long mtime = Files.getLastModifiedTime(original).toMillis();
    Path dir = variantDir(mediaId);
    Path dest = dir.resolve(variantKey + "-" + size + "-" + mtime + ".webp").normalize();
    if (!dest.startsWith(mediaRoot())) {
      throw new IllegalStateException("variant path escaped media root");
    }
    return dest;
  }

  private Path mediaRoot() {
    return Path.of(props.getMediaDir()).toAbsolutePath().normalize();
  }

  private static boolean isFresh(Path dest, Path original) throws Exception {
    return Files.isRegularFile(dest)
        && Files.size(dest) > 0
        && Files.getLastModifiedTime(dest).compareTo(Files.getLastModifiedTime(original)) >= 0;
  }

  static int[] readDimensions(Path path) {
    try (ImageInputStream input = ImageIO.createImageInputStream(path.toFile())) {
      if (input == null) {
        return null;
      }
      Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) {
        return null;
      }
      ImageReader reader = readers.next();
      try {
        reader.setInput(input, true, true);
        return new int[] {reader.getWidth(0), reader.getHeight(0)};
      } finally {
        reader.dispose();
      }
    } catch (Exception e) {
      return null;
    }
  }
}
