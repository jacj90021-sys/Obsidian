package com.example.engine.adblock

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

sealed class SurrogateBuildResult {
  data class Success(
    val response: WebResourceResponse,
    val mimeType: String,
    val decodedSizeBytes: Int,
  ) : SurrogateBuildResult()

  data class Invalid(val reason: String) : SurrogateBuildResult()
}

/**
 * Strictly validates and decodes native `adblock-rust` surrogate `data:` URIs into safe
 * [WebResourceResponse] instances for Android System WebView and Service Worker interception.
 *
 * Security invariants:
 * - Only accepts exact `data:<mime>;base64,<payload>` URIs matching the closed 6-MIME allowlist.
 * - Enforces conservative payload size limits before Base64 allocation/decoding.
 * - Uses a pure-Kotlin strict RFC 4648 standard Base64 decoder (API 24+ compatible, rejecting
 *   whitespace, URL-safe `-`/`_` characters, non-canonical trailing bits, and malformed padding).
 * - Textual surrogate payloads reject NUL bytes and invalid UTF-8 sequences rather than silently
 *   replacing malformed characters; binary image payloads preserve exact bytes without `String`
 *   conversion and leave encoding `null`.
 * - CORS response headers (`Access-Control-Allow-Origin`, `Vary: Origin`) are attached ONLY when
 *   `Sec-Fetch-Mode: cors` pairs with a validated explicit `http(s)` `Origin` header (never `*`,
 *   never `Access-Control-Allow-Credentials`). If `Sec-Fetch-Mode: cors` lacks a valid explicit
 *   `Origin`, construction fails closed (`Invalid`) so callers fall back to an empty blocked
 *   response.
 *
 * WebView CORS limitations:
 * - Android's synchronous `shouldInterceptRequest` API does not receive CORS preflight context
 *   or full browser fetch mode metadata on all subresources/WebView versions. When `Sec-Fetch-Mode`
 *   is omitted or `no-cors`, surrogate responses carry only security headers (`Cache-Control:
 *   no-store`, `X-Content-Type-Options: nosniff`).
 */
object SurrogateResponseBuilder {

  const val MAX_DECODED_BYTES: Int = 8 * 1024
  const val MAX_ENCODED_BASE64_LENGTH: Int = ((MAX_DECODED_BYTES + 2) / 3) * 4
  private const val DATA_PREFIX = "data:"
  private const val BASE64_MARKER = ";base64,"
  private const val MAX_MIME_LENGTH = 32
  const val MAX_DATA_URI_LENGTH: Int =
    DATA_PREFIX.length + MAX_MIME_LENGTH + BASE64_MARKER.length + MAX_ENCODED_BASE64_LENGTH

  private val TEXTUAL_MIME_TYPES: Set<String> =
    setOf("application/javascript", "text/css", "text/html", "text/plain")

  private val BINARY_MIME_TYPES: Set<String> = setOf("image/gif", "image/png")

  val ALLOWED_MIME_TYPES: Set<String> = TEXTUAL_MIME_TYPES + BINARY_MIME_TYPES

  private val BASE_SECURITY_HEADERS: Map<String, String> =
    mapOf(
      "Cache-Control" to "no-store",
      "X-Content-Type-Options" to "nosniff",
    )

  // RFC 4648 standard Base64 alphabet lookup table: 0..63 valid values, -2 for '=', -1 invalid.
  private val BASE64_DECODE_TABLE: IntArray =
    IntArray(128) { -1 }.apply {
      for (c in 'A'..'Z') this[c.code] = c - 'A'
      for (c in 'a'..'z') this[c.code] = (c - 'a') + 26
      for (c in '0'..'9') this[c.code] = (c - '0') + 52
      this['+'.code] = 62
      this['/'.code] = 63
      this['='.code] = -2
    }

  fun buildFromDataUri(
    dataUri: String?,
    requestHeaders: Map<String, String>? = null,
  ): SurrogateBuildResult {
    if (dataUri == null || dataUri.isEmpty()) {
      return SurrogateBuildResult.Invalid("Empty redirect data URI")
    }
    if (dataUri.length > MAX_DATA_URI_LENGTH) {
      return SurrogateBuildResult.Invalid("Redirect data URI exceeds maximum length")
    }
    if (!dataUri.startsWith(DATA_PREFIX)) {
      return SurrogateBuildResult.Invalid("Redirect URI must start with lowercase data:")
    }

    val markerIndex = dataUri.indexOf(BASE64_MARKER, startIndex = DATA_PREFIX.length)
    if (markerIndex <= DATA_PREFIX.length) {
      return SurrogateBuildResult.Invalid("Redirect URI missing valid ;base64, marker")
    }

    val mimeType = dataUri.substring(DATA_PREFIX.length, markerIndex)
    if (mimeType !in ALLOWED_MIME_TYPES) {
      return SurrogateBuildResult.Invalid("Unsupported surrogate MIME type: $mimeType")
    }

    val encodedPayload = dataUri.substring(markerIndex + BASE64_MARKER.length)
    if (encodedPayload.isEmpty()) {
      return SurrogateBuildResult.Invalid("Empty Base64 surrogate payload")
    }
    if (encodedPayload.length > MAX_ENCODED_BASE64_LENGTH) {
      return SurrogateBuildResult.Invalid("Encoded Base64 payload exceeds limit")
    }

    val decodedBytes =
      decodeStrictStandardBase64(encodedPayload)
        ?: return SurrogateBuildResult.Invalid("Malformed Base64 surrogate payload")

    if (decodedBytes.isEmpty() || decodedBytes.size > MAX_DECODED_BYTES) {
      return SurrogateBuildResult.Invalid("Decoded surrogate payload size out of bounds")
    }

    val isTextual = mimeType in TEXTUAL_MIME_TYPES
    if (isTextual && !isValidTextualPayload(decodedBytes)) {
      return SurrogateBuildResult.Invalid("Textual surrogate payload failed UTF-8/NUL validation")
    }

    val responseHeaders =
      buildSafeResponseHeaders(requestHeaders)
        ?: return SurrogateBuildResult.Invalid("Insufficient CORS Origin context for surrogate")

    val encoding: String? = if (isTextual) "UTF-8" else null
    val response =
      WebResourceResponse(
        mimeType,
        encoding,
        200,
        "OK",
        responseHeaders,
        ByteArrayInputStream(decodedBytes),
      )
    return SurrogateBuildResult.Success(
      response = response,
      mimeType = mimeType,
      decodedSizeBytes = decodedBytes.size,
    )
  }

  private fun isValidTextualPayload(bytes: ByteArray): Boolean {
    for (b in bytes) {
      if (b.toInt() == 0) {
        return false
      }
    }
    val decoder =
      Charsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
      decoder.decode(ByteBuffer.wrap(bytes))
      true
    } catch (_: CharacterCodingException) {
      false
    }
  }

  private fun buildSafeResponseHeaders(requestHeaders: Map<String, String>?): Map<String, String>? {
    val secFetchMode =
      RequestClassifier.findHeaderIgnoreCase(requestHeaders, "Sec-Fetch-Mode")
        ?.trim()
        ?.lowercase(Locale.US)
    if (secFetchMode != "cors") {
      return BASE_SECURITY_HEADERS
    }

    val rawOrigin = RequestClassifier.findHeaderIgnoreCase(requestHeaders, "Origin")?.trim()
    val validatedOrigin = validateHttpOrigin(rawOrigin) ?: return null
    return mapOf(
      "Cache-Control" to "no-store",
      "X-Content-Type-Options" to "nosniff",
      "Access-Control-Allow-Origin" to validatedOrigin,
      "Vary" to "Origin",
    )
  }

  internal fun validateHttpOrigin(rawOrigin: String?): String? {
    val origin = rawOrigin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (origin == "*" || origin.equals("null", ignoreCase = true)) {
      return null
    }
    val schemeEnd = origin.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = origin.substring(0, schemeEnd).lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") return null

    val authority = origin.substring(schemeEnd + 3)
    if (authority.isEmpty()) return null
    // Origins MUST NOT include userinfo, paths, query strings, fragments, whitespace, or slashes.
    for (ch in authority) {
      if (ch <= ' ' || ch == '/' || ch == '?' || ch == '#' || ch == '@' || ch == '\\') {
        return null
      }
    }
    if (RequestClassifier.extractNormalizedHost(origin) == null) {
      return null
    }
    // Validate optional port when specified outside IPv6 brackets
    val portColonIndex =
      if (authority.startsWith("[")) {
        val closeBracket = authority.indexOf(']')
        if (closeBracket <= 1) return null
        if (closeBracket + 1 == authority.length) {
          -1
        } else if (authority[closeBracket + 1] == ':') {
          closeBracket + 1
        } else {
          return null
        }
      } else {
        authority.indexOf(':')
      }
    if (portColonIndex >= 0) {
      val portStr = authority.substring(portColonIndex + 1)
      val port = portStr.toIntOrNull() ?: return null
      if (portStr != port.toString() || port !in 1..65535) {
        return null
      }
    }
    return origin
  }

  /**
   * Strict pure-Kotlin RFC 4648 standard Base64 decoder (API 24+ compatible).
   * Rejects non-multiple-of-4 lengths, whitespace, `-`/`_` URL-safe characters,
   * mid-stream padding, malformed final padding, and non-zero unused trailing pad bits.
   */
  internal fun decodeStrictStandardBase64(encoded: String): ByteArray? {
    val len = encoded.length
    if (len == 0 || (len and 0x3) != 0) {
      return null
    }

    val paddingCount =
      when {
        encoded[len - 1] != '=' -> 0
        encoded[len - 2] == '=' -> 2
        else -> 1
      }
    val outLen = (len / 4) * 3 - paddingCount
    if (outLen <= 0 || outLen > MAX_DECODED_BYTES) {
      return null
    }

    val output = ByteArray(outLen)
    var outIndex = 0
    var inIndex = 0
    val table = BASE64_DECODE_TABLE

    while (inIndex < len) {
      val c0 = decodeBase64Char(encoded[inIndex], table)
      val c1 = decodeBase64Char(encoded[inIndex + 1], table)
      val c2 = decodeBase64Char(encoded[inIndex + 2], table)
      val c3 = decodeBase64Char(encoded[inIndex + 3], table)
      inIndex += 4

      if (c0 < 0 || c1 < 0) return null

      val isFinalQuartet = inIndex == len
      if (!isFinalQuartet) {
        if (c2 < 0 || c3 < 0) return null
        val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
        output[outIndex++] = (triple shr 16).toByte()
        output[outIndex++] = (triple shr 8).toByte()
        output[outIndex++] = triple.toByte()
      } else {
        when {
          c2 >= 0 && c3 >= 0 -> {
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            output[outIndex++] = (triple shr 16).toByte()
            output[outIndex++] = (triple shr 8).toByte()
            output[outIndex++] = triple.toByte()
          }
          c2 >= 0 && c3 == -2 -> {
            if ((c2 and 0x03) != 0) return null
            val pair = (c0 shl 10) or (c1 shl 4) or (c2 shr 2)
            output[outIndex++] = (pair shr 8).toByte()
            output[outIndex++] = pair.toByte()
          }
          c2 == -2 && c3 == -2 -> {
            if ((c1 and 0x0F) != 0) return null
            val single = (c0 shl 2) or (c1 shr 4)
            output[outIndex++] = single.toByte()
          }
          else -> return null
        }
      }
    }

    return output
  }

  private fun decodeBase64Char(ch: Char, table: IntArray): Int {
    val code = ch.code
    return if (code < table.size) table[code] else -1
  }
}
