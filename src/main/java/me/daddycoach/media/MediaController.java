package me.daddycoach.media;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import me.daddycoach.common.ApiResponse;
import me.daddycoach.common.RequestIds;
import me.daddycoach.security.AuthContext;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/media")
public class MediaController {
  private final MediaService mediaService;

  public MediaController(MediaService mediaService) {
    this.mediaService = mediaService;
  }

  @PostMapping("/uploads")
  public ApiResponse<Map<String, Object>> upload(
      @RequestParam("purpose") String purpose,
      @RequestPart("file") MultipartFile file) {
    return ApiResponse.ok(mediaService.upload(AuthContext.require(), purpose, file), RequestIds.current());
  }

  @DeleteMapping("/{id}")
  public ApiResponse<Object> delete(@PathVariable String id) {
    mediaService.delete(AuthContext.require(), id);
    return ApiResponse.ok(null, RequestIds.current());
  }

  @PostMapping("/{id}/playback")
  public ApiResponse<Map<String, Object>> playback(@PathVariable String id) {
    return ApiResponse.ok(mediaService.playback(AuthContext.require(), id), RequestIds.current());
  }

  @GetMapping("/{id}/content")
  public void content(
      @PathVariable String id,
      @RequestParam(value = "ticket", required = false) String ticket,
      HttpServletRequest request,
      HttpServletResponse response) {
    mediaService.stream(id, ticket, AuthContext.get(), request, response);
  }
}
