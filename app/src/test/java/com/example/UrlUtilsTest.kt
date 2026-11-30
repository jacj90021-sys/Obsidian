package com.example

import com.example.data.SearchEngine
import com.example.engine.UrlUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlUtilsTest {
  @Test
  fun `domain without scheme resolves to https`() {
    assertEquals(
      "https://github.com",
      UrlUtils.resolveInputToUrl("github.com", SearchEngine.GOOGLE),
    )
  }

  @Test
  fun `full http url stays intact`() {
    assertEquals(
      "http://example.org/test",
      UrlUtils.resolveInputToUrl("http://example.org/test", SearchEngine.GOOGLE),
    )
  }

  @Test
  fun `search phrase resolves to selected search engine`() {
    assertEquals(
      "https://duckduckgo.com/?q=kotlin+compose",
      UrlUtils.resolveInputToUrl("kotlin compose", SearchEngine.DUCKDUCKGO),
    )
  }

  @Test
  fun `isSecureUrl identifies https`() {
    assertTrue(UrlUtils.isSecureUrl("https://www.google.com"))
    assertFalse(UrlUtils.isSecureUrl("http://example.com"))
  }
}
