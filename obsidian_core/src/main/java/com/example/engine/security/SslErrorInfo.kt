package com.example.engine.security

import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

data class SslErrorInfo(
  val tabId: String,
  val navigationUrl: String,
  val host: String,
  val primaryError: Int,
  val errorCategoryLabel: String,
  val errorCategories: List<String>,
  val issuerName: String,
  val issuedToName: String,
  val validFrom: String,
  val validUntil: String,
  val sha256Fingerprint: String,
) {
  companion object {
    fun fromSslError(tabId: String, error: SslError): SslErrorInfo {
      val navigationUrl = error.url.orEmpty()
      val host = extractHost(navigationUrl)
      val primaryError = error.primaryError
      val categories = collectErrorCategories(error, primaryError)
      val cert = error.certificate
      val issuer =
        cert?.issuedBy?.let { it.cName?.takeIf(String::isNotBlank) ?: it.dName?.takeIf(String::isNotBlank) }
          ?: "Unavailable"
      val issuedTo =
        cert?.issuedTo?.let { it.cName?.takeIf(String::isNotBlank) ?: it.dName?.takeIf(String::isNotBlank) }
          ?: "Unavailable"
      val validFrom = formatCertDate(cert?.validNotBeforeDate)
      val validUntil = formatCertDate(cert?.validNotAfterDate)
      val fingerprint = extractSha256Fingerprint(cert)

      return SslErrorInfo(
        tabId = tabId,
        navigationUrl = navigationUrl,
        host = host,
        primaryError = primaryError,
        errorCategoryLabel = mapPrimaryErrorLabel(primaryError),
        errorCategories = categories,
        issuerName = issuer,
        issuedToName = issuedTo,
        validFrom = validFrom,
        validUntil = validUntil,
        sha256Fingerprint = fingerprint,
      )
    }

    internal fun extractHost(url: String): String {
      if (url.isBlank()) return ""
      return try {
        Uri.parse(url).host?.lowercase(Locale.ROOT).orEmpty()
      } catch (_: Exception) {
        ""
      }
    }

    internal fun mapPrimaryErrorLabel(primaryError: Int): String {
      return when (primaryError) {
        SslError.SSL_NOTYETVALID -> "Certificate not yet valid"
        SslError.SSL_EXPIRED -> "Certificate expired"
        SslError.SSL_IDMISMATCH -> "Hostname mismatch"
        SslError.SSL_UNTRUSTED -> "Untrusted certificate authority"
        SslError.SSL_DATE_INVALID -> "Invalid certificate date"
        SslError.SSL_INVALID -> "Invalid certificate"
        else -> "SSL certificate error"
      }
    }

    private fun collectErrorCategories(error: SslError, primaryError: Int): List<String> {
      val flags =
        listOf(
          SslError.SSL_UNTRUSTED,
          SslError.SSL_EXPIRED,
          SslError.SSL_IDMISMATCH,
          SslError.SSL_NOTYETVALID,
          SslError.SSL_DATE_INVALID,
          SslError.SSL_INVALID,
        )
      val matched =
        flags.filter { flag ->
          try {
            error.hasError(flag)
          } catch (_: Exception) {
            false
          }
        }.map(::mapPrimaryErrorLabel)
      return matched.ifEmpty { listOf(mapPrimaryErrorLabel(primaryError)) }
    }

    internal fun formatCertDate(date: Date?): String {
      if (date == null) return "Unavailable"
      return try {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm 'UTC'", Locale.US)
        formatter.timeZone = TimeZone.getTimeZone("UTC")
        formatter.format(date)
      } catch (_: Exception) {
        "Unavailable"
      }
    }

    internal fun extractSha256Fingerprint(certificate: SslCertificate?): String {
      if (certificate == null) return "Unavailable"
      val encoded: ByteArray? =
        try {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            certificate.x509Certificate?.encoded
          } else {
            null
          } ?: SslCertificate.saveState(certificate)?.getByteArray("x509-certificate")
        } catch (_: Exception) {
          null
        }
      if (encoded == null || encoded.isEmpty()) return "Unavailable"
      return sha256ColonHex(encoded)
    }

    @VisibleForTesting
    fun sha256ColonHex(bytes: ByteArray): String {
      return try {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        digest.joinToString(":") { b -> "%02X".format(b.toInt() and 0xFF) }
      } catch (_: Exception) {
        "Unavailable"
      }
    }
  }
}

/**
 * Holds strictly scoped, in-memory SSL certificate exceptions limited to a single
 * `(tabId, host, primaryError, sha256Fingerprint)` tuple for the current session only.
 */
class ScopedSslExceptionStore {
  private data class ExceptionEntry(
    val host: String,
    val primaryError: Int,
    val sha256Fingerprint: String,
  )

  private val entriesByTab = ConcurrentHashMap<String, MutableSet<ExceptionEntry>>()

  fun allowForTabSession(info: SslErrorInfo) {
    if (info.host.isBlank()) return
    val set = entriesByTab.computeIfAbsent(info.tabId) { ConcurrentHashMap.newKeySet() }
    set.add(
      ExceptionEntry(
        host = info.host.lowercase(Locale.ROOT),
        primaryError = info.primaryError,
        sha256Fingerprint = info.sha256Fingerprint,
      )
    )
  }

  fun isAllowed(tabId: String, info: SslErrorInfo): Boolean {
    if (info.host.isBlank()) return false
    val set = entriesByTab[tabId] ?: return false
    return set.contains(
      ExceptionEntry(
        host = info.host.lowercase(Locale.ROOT),
        primaryError = info.primaryError,
        sha256Fingerprint = info.sha256Fingerprint,
      )
    )
  }

  fun clearTab(tabId: String) {
    entriesByTab.remove(tabId)
  }

  fun clearAll() {
    entriesByTab.clear()
  }
}

data class SafeBrowsingWarningInfo(
  val tabId: String,
  val url: String,
  val host: String,
  val threatType: Int,
  val threatLabel: String,
  val requestId: Long,
  val canProceedWithOverride: Boolean,
) {
  companion object {
    fun threatLabelFor(threatType: Int): String {
      return when (threatType) {
        WebViewClient.SAFE_BROWSING_THREAT_MALWARE -> "Malware detected"
        WebViewClient.SAFE_BROWSING_THREAT_PHISHING -> "Deceptive / phishing site"
        WebViewClient.SAFE_BROWSING_THREAT_UNWANTED_SOFTWARE -> "Unwanted software"
        WebViewClient.SAFE_BROWSING_THREAT_BILLING -> "Potential billing threat"
        else -> "Dangerous website"
      }
    }
  }
}
