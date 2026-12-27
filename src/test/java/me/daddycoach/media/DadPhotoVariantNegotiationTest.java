package me.daddycoach.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class DadPhotoVariantNegotiationTest {
  @Test
  void starAcceptAndMissingAcceptKeepWebp() {
    assertFalse(DadPhotoVariantService.acceptRejectsWebp(null));
    assertFalse(DadPhotoVariantService.acceptRejectsWebp("*/*"));
    assertFalse(DadPhotoVariantService.acceptRejectsWebp("image/*"));
    assertFalse(DadPhotoVariantService.acceptRejectsWebp("image/webp,image/png"));
  }

  @Test
  void explicitNonWebpAcceptFallsBackToOriginal() {
    assertTrue(DadPhotoVariantService.acceptRejectsWebp("image/png"));
    assertTrue(DadPhotoVariantService.acceptRejectsWebp("image/jpeg,image/png"));
    assertTrue(DadPhotoVariantService.acceptRejectsWebp("image/webp;q=0,*/*"));
  }

  @Test
  void sceneDefaultsAndOriginalOverride() {
    assertEquals(512, DadPhotoVariantService.defaultEdge("avatar"));
    assertEquals(1024, DadPhotoVariantService.defaultEdge("pb_celebration"));
    assertEquals(256, DadPhotoVariantService.edgeFor("thumb", "pb_celebration"));
    MockHttpServletRequest original = new MockHttpServletRequest();
    original.setParameter("variant", "original");
    assertTrue(DadPhotoVariantService.wantsOriginal(original));
    MockHttpServletRequest raw = new MockHttpServletRequest();
    raw.setParameter("raw", "1");
    assertTrue(DadPhotoVariantService.wantsOriginal(raw));
  }

  @Test
  void etagMatchingAcceptsQuotedAndWildcard() {
    String etag = MediaService.strongEtag("media1", "avatar", 1234, 99L);
    assertTrue(MediaService.matchesEtag(etag, etag));
    assertTrue(MediaService.matchesEtag("W/" + etag, etag));
    assertTrue(MediaService.matchesEtag("*", etag));
    assertFalse(MediaService.matchesEtag("\"other\"", etag));
  }
}
