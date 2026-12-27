package me.daddycoach.media;

import java.io.IOException;
import java.util.Locale;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

public final class ClientDisconnects {
  private ClientDisconnects() {}

  public static boolean isClientAbort(Throwable error) {
    Throwable current = error;
    while (current != null) {
      if (current instanceof ClientAbortException || current instanceof AsyncRequestNotUsableException) {
        return true;
      }
      if (current instanceof IOException && messageLooksLikeDisconnect(current.getMessage())) {
        return true;
      }
      if (messageLooksLikeDisconnect(current.getMessage())
          && current.getClass().getName().contains("ClientAbort")) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  static boolean messageLooksLikeDisconnect(String message) {
    if (message == null || message.isBlank()) {
      return false;
    }
    String lower = message.toLowerCase(Locale.ROOT);
    return lower.contains("broken pipe")
        || lower.contains("connection reset by peer")
        || lower.contains("connection reset")
        || lower.contains("an established connection was aborted")
        || lower.contains("你的主机中的软件中止了一个已建立的连接");
  }
}
