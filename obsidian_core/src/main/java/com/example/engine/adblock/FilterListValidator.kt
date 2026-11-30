package com.example.engine.adblock

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

data class ValidatedFilterList(
  val text: String,
  val contentHash: String,
  val sizeBytes: Long,
  val ruleCount: Int,
  val networkRuleCount: Int,
  val headerTitle: String?,
  val headerVersion: String?,
  val expiresHours: Int?,
)

sealed class FilterListValidationResult {
  data class Valid(val list: ValidatedFilterList) : FilterListValidationResult()

  data class Invalid(val reason: String) : FilterListValidationResult()
}

/**
 * Validates downloaded or stored filter-list payloads before storage or native engine loading.
 *
 * Enforces strict size bounds, rejects binary/executable/HTML/XML payloads (including `.so`, `.dex`,
 * `.jar`/ZIP magic headers to uphold no-DCL safety), decodes UTF-8 strictly, and computes exact
 * SHA-256 digests and active rule-line counts without synthetic estimates.
 */
object FilterListValidator {
  const val MAX_LIST_SIZE_BYTES: Long = 15L * 1024L * 1024L

  private val COSMETIC_MARKERS = arrayOf("##", "#@#", "#?#", "#@?#", "#$#", "#@$#")
  private val EXPIRES_REGEX =
    Regex("""^!\s*Expires:\s*(\d+)\s*(day|days|hour|hours)\b""", RegexOption.IGNORE_CASE)
  private val VERSION_REGEX = Regex("""^!\s*Version:\s*(.+)$""", RegexOption.IGNORE_CASE)
  private val TITLE_REGEX = Regex("""^!\s*Title:\s*(.+)$""", RegexOption.IGNORE_CASE)

  fun validate(bytes: ByteArray): FilterListValidationResult {
    if (bytes.isEmpty()) {
      return FilterListValidationResult.Invalid("Filter list payload is empty.")
    }
    if (bytes.size.toLong() > MAX_LIST_SIZE_BYTES) {
      return FilterListValidationResult.Invalid(
        "Filter list exceeds maximum allowed size (${bytes.size} > $MAX_LIST_SIZE_BYTES bytes)."
      )
    }
    if (looksBinaryOrExecutable(bytes)) {
      return FilterListValidationResult.Invalid("Rejected binary or archive payload.")
    }

    val decoded =
      try {
        StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString()
      } catch (_: CharacterCodingException) {
        return FilterListValidationResult.Invalid("Payload is not valid UTF-8 text.")
      }

    val normalizedText = decoded.removePrefix("\uFEFF")
    if (normalizedText.isBlank()) {
      return FilterListValidationResult.Invalid("Filter list contains only whitespace.")
    }

    var firstNonBlankLinesChecked = 0
    var ruleCount = 0
    var networkRuleCount = 0
    var syntaxSignalCount = 0
    var headerTitle: String? = null
    var headerVersion: String? = null
    var expiresHours: Int? = null

    val lineSequence = normalizedText.lineSequence()
    for (rawLine in lineSequence) {
      val line = rawLine.trim()
      if (line.isEmpty()) continue

      if (firstNonBlankLinesChecked < 5) {
        firstNonBlankLinesChecked += 1
        val lower = line.lowercase(Locale.US)
        if (
          lower.startsWith("<!doctype") ||
            lower.startsWith("<html") ||
            lower.startsWith("<head") ||
            lower.startsWith("<body") ||
            lower.startsWith("<?xml")
        ) {
          return FilterListValidationResult.Invalid("Rejected HTML/XML response instead of filter list.")
        }
        if (firstNonBlankLinesChecked == 1 && (lower.startsWith("{") || lower.startsWith("<error"))) {
          return FilterListValidationResult.Invalid("Rejected JSON/XML error payload.")
        }
      }

      if (line.startsWith("!") || line.startsWith("[")) {
        if (headerTitle == null) {
          TITLE_REGEX.matchEntire(line)?.let { headerTitle = it.groupValues[1].trim() }
        }
        if (headerVersion == null) {
          VERSION_REGEX.matchEntire(line)?.let { headerVersion = it.groupValues[1].trim() }
        }
        if (expiresHours == null) {
          EXPIRES_REGEX.find(line)?.let { match ->
            val value = match.groupValues[1].toIntOrNull()
            val unit = match.groupValues[2].lowercase(Locale.US)
            if (value != null && value > 0) {
              expiresHours = if (unit.startsWith("day")) value * 24 else value
            }
          }
        }
        continue
      }

      ruleCount += 1
      val isCosmetic = COSMETIC_MARKERS.any { marker -> line.contains(marker) }
      if (!isCosmetic) {
        networkRuleCount += 1
      }
      if (hasFilterSyntaxToken(line)) {
        syntaxSignalCount += 1
      }
    }

    if (ruleCount == 0) {
      return FilterListValidationResult.Invalid("Filter list contains zero active rules.")
    }
    if (syntaxSignalCount == 0) {
      return FilterListValidationResult.Invalid("Payload does not contain valid ABP/EasyList rule syntax.")
    }

    val sha256 = sha256Hex(bytes)
    return FilterListValidationResult.Valid(
      ValidatedFilterList(
        text = normalizedText,
        contentHash = sha256,
        sizeBytes = bytes.size.toLong(),
        ruleCount = ruleCount,
        networkRuleCount = networkRuleCount,
        headerTitle = headerTitle,
        headerVersion = headerVersion,
        expiresHours = expiresHours,
      )
    )
  }

  fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val hex = CharArray(digest.size * 2)
    for (i in digest.indices) {
      val v = digest[i].toInt() and 0xFF
      hex[i * 2] = HEX_DIGITS[v ushr 4]
      hex[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
    }
    return String(hex)
  }

  private val HEX_DIGITS = "0123456789abcdef".toCharArray()

  private fun hasFilterSyntaxToken(line: String): Boolean {
    return line.startsWith("||") ||
      line.startsWith("@@") ||
      line.startsWith("|") ||
      line.startsWith("/") ||
      line.startsWith("-") ||
      line.startsWith("&") ||
      line.startsWith(".") ||
      line.contains('^') ||
      line.contains('$') ||
      line.contains('*') ||
      COSMETIC_MARKERS.any { line.contains(it) }
  }

  private fun looksBinaryOrExecutable(bytes: ByteArray): Boolean {
    // Reject NUL bytes anywhere in prefix (first 8 KiB) or executable/archive magic headers
    if (bytes.size >= 4) {
      // ELF (.so)
      if (bytes[0] == 0x7F.toByte() && bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte()) {
        return true
      }
      // DEX / ODEX
      if (bytes[0] == 'd'.code.toByte() && bytes[1] == 'e'.code.toByte() && (bytes[2] == 'x'.code.toByte() || bytes[2] == 'y'.code.toByte()) && bytes[3] == '\n'.code.toByte()) {
        return true
      }
    }
    if (bytes.size >= 2) {
      // ZIP / JAR / APK
      if (bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) return true
      // PE / DOS executable
      if (bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()) return true
      // GZIP compressed binary (not plain text)
      if (bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) return true
    }
    val scanLimit = minOf(bytes.size, 8192)
    for (i in 0 until scanLimit) {
      if (bytes[i] == 0.toByte()) return true
    }
    return false
  }
}
