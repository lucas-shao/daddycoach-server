package me.daddycoach.media;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.Test;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

class ClientDisconnectsTest {
  @Test
  void detectsAbortBrokenPipeAndReset() {
    assertTrue(ClientDisconnects.isClientAbort(new ClientAbortException(new IOException("Broken pipe"))));
    assertTrue(ClientDisconnects.isClientAbort(new AsyncRequestNotUsableException("response no longer usable")));
    assertTrue(ClientDisconnects.isClientAbort(new IOException("Broken pipe")));
    assertTrue(ClientDisconnects.isClientAbort(new RuntimeException(new IOException("Connection reset by peer"))));
    assertTrue(ClientDisconnects.isClientAbort(new IOException("An established connection was aborted by the software in your host machine")));
    assertFalse(ClientDisconnects.isClientAbort(new IOException("No space left on device")));
    assertFalse(ClientDisconnects.isClientAbort(new IllegalStateException("disk failed")));
  }
}
