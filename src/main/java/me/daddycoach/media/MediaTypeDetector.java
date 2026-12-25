package me.daddycoach.media;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

public final class MediaTypeDetector {
  private static final Set<String> AUDIO_PURPOSES = Set.of(
      "INCOMPLETE_REASON_VOICE", "ENGLISH_ATTEMPT_RECORDING", "DAD_NOTE_AUDIO", "DAD_VOICE_CLIP");
  private static final Set<String> IOS_AUDIO_MIMES = Set.of(
      "audio/mp4", "audio/m4a", "audio/x-m4a",
      "audio/wav", "audio/x-wav", "audio/wave",
      "audio/aac", "audio/mpeg", "audio/x-caf");
  private static final Set<String> TRANSCODE_AUDIO_MIMES = Set.of("audio/webm", "audio/ogg");

  private MediaTypeDetector() {}

  public record Detected(String mime, String kind) {}

  public static Detected detect(byte[] bytes) {
    return detect(bytes, null);
  }

  public static Detected detect(byte[] bytes, String declaredMime) {
    if (bytes == null || bytes.length < 4) {
      return null;
    }
    if (bytes.length >= 12) {
      if (startsWith(bytes, new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) {
        return new Detected("image/jpeg", "image");
      }
      if (startsWith(bytes, new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A})) {
        return new Detected("image/png", "image");
      }
      if (ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WEBP")) {
        return new Detected("image/webp", "image");
      }
      if (ascii(bytes, 4, "ftyp")) {
        String brand = new String(bytes, 8, Math.min(4, bytes.length - 8), StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
        if (Set.of("heic", "heix", "heif", "mif1", "msf1", "hevc").contains(brand)) {
          return new Detected("image/heic", "image");
        }
        if (Set.of("m4a ", "m4a", "mp41", "mp42", "isom", "iso2").contains(brand) || brand.startsWith("m4a")) {
          return new Detected("audio/mp4", "audio");
        }
        return new Detected("audio/mp4", "audio");
      }
      if (ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WAVE")) {
        return new Detected("audio/wav", "audio");
      }
      if (ascii(bytes, 0, "caff")) {
        return new Detected("audio/x-caf", "audio");
      }
    }
    if (ascii(bytes, 0, "OggS")) {
      return new Detected("audio/ogg", "audio");
    }
    if (bytes[0] == 0x1A && bytes[1] == 0x45 && bytes[2] == (byte) 0xDF && bytes[3] == (byte) 0xA3) {
      return new Detected("audio/webm", "audio");
    }
    if (bytes.length >= 2 && ascii(bytes, 0, "ID3")) {
      return new Detected("audio/mpeg", "audio");
    }
    if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF) {
      int b1 = bytes[1] & 0xFF;
      if ((b1 & 0xF6) == 0xF0) {
        return new Detected("audio/aac", "audio");
      }
      if ((b1 & 0xE0) == 0xE0) {
        return new Detected("audio/mpeg", "audio");
      }
    }
    String declared = canonicalAudioMime(declaredMime);
    if (declared != null && TRANSCODE_AUDIO_MIMES.contains(declared)) {
      if ("audio/ogg".equals(declared) && ascii(bytes, 0, "OggS")) {
        return new Detected("audio/ogg", "audio");
      }
      if ("audio/webm".equals(declared) && bytes[0] == 0x1A && bytes[1] == 0x45
          && bytes[2] == (byte) 0xDF && bytes[3] == (byte) 0xA3) {
        return new Detected("audio/webm", "audio");
      }
    }
    return null;
  }

  public static boolean allowed(String purpose, Detected detected) {
    if (detected == null) {
      return false;
    }
    String mime = canonicalAudioMime(detected.mime());
    if (mime == null) {
      mime = detected.mime();
    }
    return switch (purpose) {
      case "RECOGNITION_CROP", "DAD_PHOTO" -> Set.of("image/jpeg", "image/png", "image/webp", "image/heic").contains(detected.mime());
      case "INCOMPLETE_REASON_VOICE", "ENGLISH_ATTEMPT_RECORDING", "DAD_NOTE_AUDIO", "DAD_VOICE_CLIP" ->
          IOS_AUDIO_MIMES.contains(mime) || TRANSCODE_AUDIO_MIMES.contains(mime);
      default -> false;
    };
  }

  public static boolean isAudioPurpose(String purpose) {
    return purpose != null && AUDIO_PURPOSES.contains(purpose);
  }

  public static boolean needsTranscode(Detected detected) {
    if (detected == null) {
      return false;
    }
    return needsTranscodeMime(detected.mime());
  }

  public static boolean needsTranscodeMime(String mime) {
    String canonical = canonicalAudioMime(mime);
    return canonical != null && TRANSCODE_AUDIO_MIMES.contains(canonical);
  }

  public static boolean iosCompatible(String mime) {
    String canonical = canonicalAudioMime(mime);
    return canonical != null && IOS_AUDIO_MIMES.contains(canonical);
  }

  public static String normalizeMime(String mime) {
    if (mime == null) {
      return null;
    }
    String trimmed = mime.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    int semi = trimmed.indexOf(';');
    String base = (semi >= 0 ? trimmed.substring(0, semi) : trimmed).trim();
    return base.isEmpty() ? null : base.toLowerCase(Locale.ROOT);
  }

  public static String canonicalAudioMime(String mime) {
    String normalized = normalizeMime(mime);
    if (normalized == null) {
      return null;
    }
    return switch (normalized) {
      case "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/mp4a-latm" -> "audio/mp4";
      case "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "audio/wav";
      case "audio/aac", "audio/x-aac", "audio/aacp" -> "audio/aac";
      case "audio/mpeg", "audio/mp3", "audio/x-mpeg", "audio/x-mp3" -> "audio/mpeg";
      case "audio/webm" -> "audio/webm";
      case "audio/ogg", "audio/opus", "application/ogg" -> "audio/ogg";
      case "audio/x-caf", "audio/caf" -> "audio/x-caf";
      default -> normalized;
    };
  }

  public static long maxBytes(String purpose) {
    return "DAD_NOTE_AUDIO".equals(purpose) || "ENGLISH_ATTEMPT_RECORDING".equals(purpose) ? 20L * 1024 * 1024 : 10L * 1024 * 1024;
  }

  private static boolean startsWith(byte[] bytes, byte[] prefix) {
    if (bytes.length < prefix.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (bytes[i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }

  private static boolean ascii(byte[] bytes, int offset, String text) {
    if (bytes.length < offset + text.length()) {
      return false;
    }
    for (int i = 0; i < text.length(); i++) {
      if (bytes[offset + i] != (byte) text.charAt(i)) {
        return false;
      }
    }
    return true;
  }
}
