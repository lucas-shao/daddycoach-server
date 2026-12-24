package me.daddycoach.media;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

public final class MediaTypeDetector {
  private MediaTypeDetector() {}

  public record Detected(String mime, String kind) {}

  public static Detected detect(byte[] bytes) {
    if (bytes == null || bytes.length < 12) {
      return null;
    }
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
    if (ascii(bytes, 0, "OggS")) {
      return new Detected("audio/ogg", "audio");
    }
    if (bytes[0] == 0x1A && bytes[1] == 0x45 && bytes[2] == (byte) 0xDF && bytes[3] == (byte) 0xA3) {
      return new Detected("audio/webm", "audio");
    }
    if (ascii(bytes, 0, "ID3") || ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xE0) == 0xE0)) {
      return new Detected("audio/mpeg", "audio");
    }
    return null;
  }

  public static boolean allowed(String purpose, Detected detected) {
    if (detected == null) {
      return false;
    }
    return switch (purpose) {
      case "RECOGNITION_CROP", "DAD_PHOTO" -> Set.of("image/jpeg", "image/png", "image/webp", "image/heic").contains(detected.mime());
      case "INCOMPLETE_REASON_VOICE", "ENGLISH_ATTEMPT_RECORDING" ->
          Set.of("audio/mp4", "audio/wav", "audio/x-caf").contains(detected.mime());
      case "DAD_NOTE_AUDIO" ->
          Set.of("audio/mp4", "audio/webm", "audio/ogg", "audio/wav", "audio/mpeg").contains(detected.mime());
      case "DAD_VOICE_CLIP" -> Set.of("audio/mp4", "audio/mpeg", "audio/wav").contains(detected.mime());
      default -> false;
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
