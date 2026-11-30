package com.example.engine.adblock

import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import com.example.engine.security.CookieHardeningPolicy
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.cert.CertificateException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory

interface CookieStoreBridge {
  fun getCookie(url: String): String?

  fun setCookie(url: String, setCookieHeader: String)
}

object AndroidCookieManagerBridge : CookieStoreBridge {
  override fun getCookie(url: String): String? {
    return try {
      CookieManager.getInstance().getCookie(url)
    } catch (_: Throwable) {
      null
    }
  }

  override fun setCookie(url: String, setCookieHeader: String) {
    try {
      CookieManager.getInstance().setCookie(url, setCookieHeader)
    } catch (_: Throwable) {
      // Safe fallback when Chromium CookieManager provider is unavailable.
    }
  }
}

class ProfileCookieStoreBridge(
  private val cookieManagerProvider: () -> CookieManager?,
) : CookieStoreBridge {
  override fun getCookie(url: String): String? {
    return try {
      cookieManagerProvider()?.getCookie(url)
    } catch (_: Throwable) {
      null
    }
  }

  override fun setCookie(url: String, setCookieHeader: String) {
    try {
      cookieManagerProvider()?.setCookie(url, setCookieHeader)
    } catch (_: Throwable) {
      // Fail closed cleanly without touching normal CookieManager.getInstance().
    }
  }
}

data class SubresourceTransportRequest(
  val rewrittenUrl: String,
  val method: String = "GET",
  val headers: Map<String, String> = emptyMap(),
  val sourceUrl: String = "",
  val allowThirdPartyCookies: (String?) -> Boolean = { false },
  val evaluateRedirectHop: (hopUrl: String, hopHeaders: Map<String, String>) -> WebViewRequestInterceptor.RequestInterceptionDecision =
    { _, _ -> WebViewRequestInterceptor.RequestInterceptionDecision.Allow(null) },
  val preConnectCheck: ((hopUrl: String, sourceUrl: String, method: String) -> TrackerDomainCheckResult)? =
    null,
  val cookieHardeningEnabled: Boolean = true,
  val crossSiteHeaderIsolationEnabled: Boolean = true,
)

sealed class SubresourceTransportResult {
  data class Success(
    val response: WebResourceResponse,
    val finalUrl: String,
    val redirectCount: Int,
  ) : SubresourceTransportResult()

  data class InterceptedRedirect(
    val response: WebResourceResponse,
    val isSurrogate: Boolean,
    val hopUrl: String,
  ) : SubresourceTransportResult()

  data class SecurityRejected(
    val reason: String,
    val failClosedResponse: WebResourceResponse,
  ) : SubresourceTransportResult()

  data class NetworkFailure(
    val reason: String,
    val failClosedResponse: WebResourceResponse,
  ) : SubresourceTransportResult()
}

interface SubresourceTransport {
  fun execute(request: SubresourceTransportRequest): SubresourceTransportResult
}

/**
 * Unbuffered streaming [InputStream] backed by an open [HttpURLConnection].
 * Disconnects the underlying connection idempotently only after WebView finishes consuming and
 * closing the stream, avoiding premature stream closure and avoiding loading large bodies into RAM.
 */
internal class ConnectionBackedInputStream(
  delegate: InputStream,
  private val connection: HttpURLConnection,
) : FilterInputStream(delegate) {
  private val closed = AtomicBoolean(false)

  override fun close() {
    if (closed.compareAndSet(false, true)) {
      try {
        super.close()
      } finally {
        connection.disconnect()
      }
    }
  }
}

/**
 * Selective in-process HTTP/HTTPS transport used ONLY for subresource & Service Worker requests
 * with a validated `$removeparam` rewrite.
 *
 * Security & compatibility invariants:
 * - Uses platform default TLS verification (`HttpsURLConnection`) unless explicit test TLS
 *   components are injected; certificate and hostname verification errors fail closed immediately.
 * - Rejects HTTPS -> HTTP redirect downgrades and non-HTTP(S) redirect targets.
 * - Preserves `Authorization` strictly on the initial origin and strips it on cross-origin hops.
 * - Synchronizes cookies via [CookieStoreBridge] ONLY for first-party hops or sites where P13-B
 *   per-site third-party cookie permission is enabled (default blocked).
 * - Streams response bodies directly through [ConnectionBackedInputStream] without full-body
 *   in-memory buffering, decoding `gzip`/`deflate` on the fly when applicable.
 */
class HttpUrlConnectionSubresourceTransport(
  private val cookieStore: CookieStoreBridge = AndroidCookieManagerBridge,
  private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
  private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
  private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
  private val sslSocketFactory: SSLSocketFactory? = null,
  private val hostnameVerifier: HostnameVerifier? = null,
) : SubresourceTransport {

  override fun execute(request: SubresourceTransportRequest): SubresourceTransportResult {
    val initialOrigin = parseOriginKey(request.rewrittenUrl)
      ?: return SubresourceTransportResult.SecurityRejected(
        reason = "Invalid rewritten URL origin",
        failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
      )

    var currentUrl = request.rewrittenUrl
    var currentMethod = normalizeMethod(request.method)
    var redirects = 0
    var remainedSameOriginAsInitial = true
    var sawCrossSiteHop =
      request.sourceUrl.isNotBlank() &&
        RequestClassifier.classifyParty(currentUrl, request.sourceUrl) == PartyRelationship.THIRD_PARTY
    val visitedHopUrls = HashSet<String>(maxRedirects + 2).apply { add(currentUrl) }

    while (redirects <= maxRedirects) {
      val currentOrigin = parseOriginKey(currentUrl)
        ?: return SubresourceTransportResult.SecurityRejected(
          reason = "Invalid hop URL origin",
          failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
        )
      if (currentOrigin != initialOrigin) {
        remainedSameOriginAsInitial = false
      }
      val preConnect = request.preConnectCheck?.invoke(currentUrl, request.sourceUrl, currentMethod)
      if (preConnect != null && preConnect.blocked) {
        return SubresourceTransportResult.SecurityRejected(
          reason = preConnect.reason ?: "Blocked tracker domain before DNS resolution",
          failClosedResponse = createFailClosedResponse(403, "Forbidden"),
        )
      }
      val cookiesPermitted =
        areCookiesPermittedForHop(
          hopUrl = currentUrl,
          sourceUrl = request.sourceUrl,
          allowThirdPartyCookies = request.allowThirdPartyCookies,
        )

      val outgoingHeaders =
        buildOutgoingHeaders(
          originalHeaders = request.headers,
          includeAuthorization = remainedSameOriginAsInitial,
          hopUrl = currentUrl,
          cookiesPermitted = cookiesPermitted,
          crossSiteIsolation = request.crossSiteHeaderIsolationEnabled,
          isCrossSiteContext = sawCrossSiteHop || !remainedSameOriginAsInitial,
        )

      val connection: HttpURLConnection =
        try {
          openConfiguredConnection(currentUrl, currentMethod, outgoingHeaders)
        } catch (e: IOException) {
          return SubresourceTransportResult.NetworkFailure(
            reason = "Connection setup failed: ${e.javaClass.simpleName}",
            failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
          )
        }

      var handoffStreamToCaller = false
      try {
        val statusCode = connection.responseCode
        val headerFields = connection.headerFields

        if (cookiesPermitted) {
          persistSetCookies(
            hopUrl = currentUrl,
            sourceUrl = request.sourceUrl,
            headerFields = headerFields,
            cookiesPermitted = cookiesPermitted,
            cookieHardeningEnabled = request.cookieHardeningEnabled,
          )
        }

        if (statusCode in REDIRECT_STATUS_CODES) {
          val rawLocation = getFirstHeaderIgnoreCase(headerFields, "Location")?.trim()
          if (rawLocation.isNullOrEmpty()) {
            return SubresourceTransportResult.NetworkFailure(
              reason = "Redirect HTTP $statusCode missing Location header",
              failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
            )
          }

          val resolvedTarget =
            try {
              URL(URL(currentUrl), rawLocation).toString()
            } catch (_: Exception) {
              return SubresourceTransportResult.SecurityRejected(
                reason = "Malformed redirect Location",
                failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
              )
            }

          val targetScheme = extractScheme(resolvedTarget)
          if (targetScheme != "http" && targetScheme != "https") {
            return SubresourceTransportResult.SecurityRejected(
              reason = "Rejected non-HTTP(S) redirect scheme",
              failClosedResponse = createFailClosedResponse(403, "Forbidden"),
            )
          }

          if (currentOrigin.scheme == "https" && targetScheme == "http") {
            return SubresourceTransportResult.SecurityRejected(
              reason = "Rejected HTTPS-to-HTTP downgrade redirect",
              failClosedResponse = createFailClosedResponse(403, "Forbidden"),
            )
          }

          redirects += 1
          if (redirects > maxRedirects) {
            return SubresourceTransportResult.NetworkFailure(
              reason = "Exceeded maximum redirect limit",
              failClosedResponse = createFailClosedResponse(508, "Loop Detected"),
            )
          }

          if (statusCode == 303 && currentMethod != "HEAD") {
            currentMethod = "GET"
          }

          connection.disconnect()
          val hopHeaders =
            buildHopEvaluationHeaders(
              originalHeaders = request.headers,
              refererUrl = currentUrl,
              targetUrl = resolvedTarget,
              currentOrigin = currentOrigin,
            )
          val nextHopUrl =
            when (val hopDecision = request.evaluateRedirectHop(resolvedTarget, hopHeaders)) {
              is WebViewRequestInterceptor.RequestInterceptionDecision.Block -> {
                return SubresourceTransportResult.InterceptedRedirect(
                  response = hopDecision.response,
                  isSurrogate = hopDecision.isSurrogate,
                  hopUrl = resolvedTarget,
                )
              }
              is WebViewRequestInterceptor.RequestInterceptionDecision.Rewrite -> hopDecision.rewrittenUrl
              is WebViewRequestInterceptor.RequestInterceptionDecision.Allow -> resolvedTarget
            }
          if (!visitedHopUrls.add(nextHopUrl)) {
            return SubresourceTransportResult.NetworkFailure(
              reason = "Redirect cycle detected",
              failClosedResponse = createFailClosedResponse(508, "Loop Detected"),
            )
          }
          if (
            RequestClassifier.classifyParty(nextHopUrl, currentUrl) == PartyRelationship.THIRD_PARTY ||
              (request.sourceUrl.isNotBlank() &&
                RequestClassifier.classifyParty(nextHopUrl, request.sourceUrl) == PartyRelationship.THIRD_PARTY)
          ) {
            sawCrossSiteHop = true
          }
          currentUrl = nextHopUrl
          continue
        }

        if (statusCode !in 100..299 && statusCode !in 400..599) {
          return SubresourceTransportResult.NetworkFailure(
            reason = "Unsupported HTTP status $statusCode for WebResourceResponse",
            failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
          )
        }

        val reasonPhrase =
          connection.responseMessage?.trim()?.takeIf { it.isNotEmpty() }
            ?: defaultReasonPhrase(statusCode)
        val (mimeType, charset) = parseContentType(getFirstHeaderIgnoreCase(headerFields, "Content-Type"))
        val contentEncoding =
          getFirstHeaderIgnoreCase(headerFields, "Content-Encoding")
            ?.trim()
            ?.lowercase(Locale.US)

        val isEmptyBodyResponse =
          currentMethod == "HEAD" || statusCode == 204 || statusCode == 205
        if (isEmptyBodyResponse) {
          val cleanHeaders = buildResponseHeaders(headerFields, stripContentEncodingAndLength = false)
          val response =
            WebResourceResponse(
              mimeType,
              charset,
              statusCode,
              reasonPhrase,
              cleanHeaders,
              ByteArrayInputStream(EMPTY_BYTES),
            )
          return SubresourceTransportResult.Success(
            response = response,
            finalUrl = currentUrl,
            redirectCount = redirects,
          )
        }

        val baseStream: InputStream =
          if (statusCode < 400) {
            connection.inputStream
          } else {
            connection.errorStream ?: ByteArrayInputStream(EMPTY_BYTES)
          }

        val (decodedStream, strippedEncoding) =
          when (contentEncoding) {
            "gzip", "x-gzip" -> GZIPInputStream(baseStream) to true
            "deflate" -> InflaterInputStream(baseStream, Inflater()) to true
            else -> baseStream to false
          }

        val responseHeaders =
          buildResponseHeaders(headerFields, stripContentEncodingAndLength = strippedEncoding)
        val streamingBody = ConnectionBackedInputStream(decodedStream, connection)
        val response =
          WebResourceResponse(
            mimeType,
            charset,
            statusCode,
            reasonPhrase,
            responseHeaders,
            streamingBody,
          )
        handoffStreamToCaller = true
        return SubresourceTransportResult.Success(
          response = response,
          finalUrl = currentUrl,
          redirectCount = redirects,
        )
      } catch (ssl: SSLException) {
        return SubresourceTransportResult.SecurityRejected(
          reason = "TLS verification failed: ${ssl.javaClass.simpleName}",
          failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
        )
      } catch (cert: CertificateException) {
        return SubresourceTransportResult.SecurityRejected(
          reason = "Certificate validation failed: ${cert.javaClass.simpleName}",
          failClosedResponse = createFailClosedResponse(502, "Bad Gateway"),
        )
      } catch (sec: SecurityException) {
        return SubresourceTransportResult.SecurityRejected(
          reason = "Security policy rejected request: ${sec.javaClass.simpleName}",
          failClosedResponse = createFailClosedResponse(403, "Forbidden"),
        )
      } catch (ioe: IOException) {
        return SubresourceTransportResult.NetworkFailure(
          reason = "HTTP I/O failed: ${ioe.javaClass.simpleName}",
          failClosedResponse = createFailClosedResponse(504, "Gateway Timeout"),
        )
      } finally {
        if (!handoffStreamToCaller) {
          connection.disconnect()
        }
      }
    }

    return SubresourceTransportResult.NetworkFailure(
      reason = "Exceeded maximum redirect limit",
      failClosedResponse = createFailClosedResponse(508, "Loop Detected"),
    )
  }

  private fun openConfiguredConnection(
    targetUrl: String,
    method: String,
    outgoingHeaders: Map<String, String>,
  ): HttpURLConnection {
    val connection = URL(targetUrl).openConnection() as HttpURLConnection
    if (connection is HttpsURLConnection) {
      sslSocketFactory?.let { connection.sslSocketFactory = it }
      hostnameVerifier?.let { connection.hostnameVerifier = it }
    }
    connection.instanceFollowRedirects = false
    connection.connectTimeout = connectTimeoutMs
    connection.readTimeout = readTimeoutMs
    connection.useCaches = false
    connection.requestMethod = method
    for ((name, value) in outgoingHeaders) {
      connection.setRequestProperty(name, value)
    }
    return connection
  }

  private fun buildOutgoingHeaders(
    originalHeaders: Map<String, String>,
    includeAuthorization: Boolean,
    hopUrl: String,
    cookiesPermitted: Boolean,
    crossSiteIsolation: Boolean,
    isCrossSiteContext: Boolean,
  ): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    var hasRange = false

    for ((rawKey, value) in originalHeaders) {
      val key = rawKey.trim()
      if (key.isEmpty()) continue
      val lower = key.lowercase(Locale.US)
      if (lower in STRIPPED_OUTGOING_HEADERS) continue
      if (lower == "authorization" && !includeAuthorization) continue
      if (crossSiteIsolation) {
        if (lower == "x-client-data") continue
        if (lower == "x-requested-with" &&
          (isCrossSiteContext || !value.trim().equals("XMLHttpRequest", ignoreCase = true))
        ) {
          continue
        }
        if (lower == "referer") {
          val trimmedReferer =
            RequestClassifier.trimRefererOriginIfCrossSite(value, hopUrl)?.takeIf { it.isNotBlank() }
          if (trimmedReferer != null) {
            result[key] = trimmedReferer
          }
          continue
        }
      }
      if (lower == "range") hasRange = true
      result[key] = value
    }

    // Avoid compressed offsets colliding with HTTP Range requests.
    result["Accept-Encoding"] = if (hasRange) "identity" else "gzip"

    if (cookiesPermitted) {
      val jarCookies = cookieStore.getCookie(hopUrl)?.takeIf { it.isNotBlank() }
      if (jarCookies != null) {
        result["Cookie"] = jarCookies
      } else {
        // Fallback ONLY if request explicitly passed Cookie without CookieManager backing.
        val explicit = RequestClassifier.findHeaderIgnoreCase(originalHeaders, "Cookie")?.takeIf { it.isNotBlank() }
        if (explicit != null) {
          result["Cookie"] = explicit
        }
      }
    }
    return result
  }

  private fun buildHopEvaluationHeaders(
    originalHeaders: Map<String, String>,
    refererUrl: String,
    targetUrl: String,
    currentOrigin: OriginKey,
  ): Map<String, String> {
    val hopHeaders = LinkedHashMap<String, String>()
    for ((k, v) in originalHeaders) {
      if (!k.equals("Referer", ignoreCase = true) &&
        !k.equals("Cookie", ignoreCase = true) &&
        !k.equals("Sec-Fetch-Site", ignoreCase = true)
      ) {
        hopHeaders[k] = v
      }
    }
    hopHeaders["Referer"] = refererUrl
    val targetOrigin = parseOriginKey(targetUrl)
    val secFetchSite =
      when {
        targetOrigin != null && targetOrigin == currentOrigin -> "same-origin"
        RequestClassifier.classifyParty(targetUrl, refererUrl) == PartyRelationship.FIRST_PARTY -> "same-site"
        else -> "cross-site"
      }
    hopHeaders["Sec-Fetch-Site"] = secFetchSite
    return hopHeaders
  }

  private fun persistSetCookies(
    hopUrl: String,
    sourceUrl: String,
    headerFields: Map<String?, List<String>?>?,
    cookiesPermitted: Boolean,
    cookieHardeningEnabled: Boolean,
  ) {
    if (headerFields.isNullOrEmpty()) return
    for ((rawKey, values) in headerFields) {
      if (rawKey != null && rawKey.equals("Set-Cookie", ignoreCase = true) && values != null) {
        for (cookieLine in values) {
          if (cookieLine.isBlank()) continue
          if (cookieHardeningEnabled) {
            val validation =
              CookieHardeningPolicy.evaluateSetCookie(
                requestUrl = hopUrl,
                sourceUrl = sourceUrl,
                rawSetCookie = cookieLine,
                allowThirdPartyCookiesForSource = cookiesPermitted,
              )
            if (validation.allowed && validation.sanitizedHeader != null) {
              cookieStore.setCookie(hopUrl, validation.sanitizedHeader)
            }
          } else {
            cookieStore.setCookie(hopUrl, cookieLine)
          }
        }
      }
    }
  }

  private fun areCookiesPermittedForHop(
    hopUrl: String,
    sourceUrl: String,
    allowThirdPartyCookies: (String?) -> Boolean,
  ): Boolean {
    if (sourceUrl.isBlank()) return false
    return when (RequestClassifier.classifyParty(hopUrl, sourceUrl)) {
      PartyRelationship.FIRST_PARTY -> true
      PartyRelationship.THIRD_PARTY -> allowThirdPartyCookies(sourceUrl)
      PartyRelationship.UNKNOWN -> false
    }
  }

  private fun buildResponseHeaders(
    headerFields: Map<String?, List<String>?>?,
    stripContentEncodingAndLength: Boolean,
  ): Map<String, String> {
    if (headerFields.isNullOrEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>()
    for ((rawKey, values) in headerFields) {
      val key = rawKey?.trim()?.takeIf { it.isNotEmpty() } ?: continue
      val lower = key.lowercase(Locale.US)
      if (lower in STRIPPED_RESPONSE_HEADERS) continue
      if (stripContentEncodingAndLength && (lower == "content-encoding" || lower == "content-length")) {
        continue
      }
      val nonEmpty = values?.filter { it.isNotBlank() }.orEmpty()
      if (nonEmpty.isNotEmpty()) {
        result[key] = nonEmpty.joinToString(", ")
      }
    }
    return result
  }

  private fun parseContentType(rawContentType: String?): Pair<String, String?> {
    if (rawContentType.isNullOrBlank()) return "application/octet-stream" to null
    val segments = rawContentType.split(';')
    val mimeType =
      segments.firstOrNull()?.trim()?.lowercase(Locale.US)?.takeIf { it.contains('/') }
        ?: "application/octet-stream"
    var charset: String? = null
    for (i in 1 until segments.size) {
      val part = segments[i].trim()
      if (part.startsWith("charset=", ignoreCase = true)) {
        val rawCharset = part.substringAfter('=').trim().trim('"', '\'')
        if (rawCharset.isNotEmpty()) {
          charset = rawCharset
          break
        }
      }
    }
    return mimeType to charset
  }

  private fun getFirstHeaderIgnoreCase(
    headerFields: Map<String?, List<String>?>?,
    targetName: String,
  ): String? {
    if (headerFields.isNullOrEmpty()) return null
    for ((key, values) in headerFields) {
      if (key != null && key.equals(targetName, ignoreCase = true)) {
        return values?.firstOrNull()
      }
    }
    return null
  }

  private data class OriginKey(val scheme: String, val host: String, val port: Int)

  private fun parseOriginKey(url: String): OriginKey? {
    val scheme = extractScheme(url) ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = RequestClassifier.extractNormalizedHost(url) ?: return null
    val schemeEnd = url.indexOf("://")
    val afterScheme = schemeEnd + 3
    var authorityEnd = url.length
    for (i in afterScheme until url.length) {
      val c = url[i]
      if (c == '/' || c == '?' || c == '#') {
        authorityEnd = i
        break
      }
    }
    val rawAuthority = url.substring(afterScheme, authorityEnd)
    val hostPort = rawAuthority.substringAfterLast('@')
    val port =
      if (hostPort.startsWith("[")) {
        val close = hostPort.indexOf(']')
        if (close <= 1) return null
        if (close + 1 < hostPort.length && hostPort[close + 1] == ':') {
          hostPort.substring(close + 2).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        } else {
          if (scheme == "https") 443 else 80
        }
      } else {
        val colon = hostPort.indexOf(':')
        if (colon >= 0) {
          hostPort.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        } else {
          if (scheme == "https") 443 else 80
        }
      }
    return OriginKey(scheme = scheme, host = host, port = port)
  }

  private fun extractScheme(url: String): String? {
    val idx = url.indexOf("://")
    if (idx <= 0) return null
    return url.substring(0, idx).lowercase(Locale.US)
  }

  private fun normalizeMethod(method: String): String {
    return if (method.trim().equals("HEAD", ignoreCase = true)) "HEAD" else "GET"
  }

  private fun defaultReasonPhrase(statusCode: Int): String =
    when (statusCode) {
      200 -> "OK"
      201 -> "Created"
      204 -> "No Content"
      206 -> "Partial Content"
      400 -> "Bad Request"
      401 -> "Unauthorized"
      403 -> "Forbidden"
      404 -> "Not Found"
      500 -> "Internal Server Error"
      502 -> "Bad Gateway"
      503 -> "Service Unavailable"
      504 -> "Gateway Timeout"
      else -> "HTTP $statusCode"
    }

  companion object {
    const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 15_000
    const val DEFAULT_READ_TIMEOUT_MS: Int = 20_000
    const val DEFAULT_MAX_REDIRECTS: Int = 5

    private val EMPTY_BYTES = ByteArray(0)
    private val FAIL_CLOSED_HEADERS = mapOf("Cache-Control" to "no-store")
    private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

    private val STRIPPED_OUTGOING_HEADERS =
      setOf(
        "host",
        "connection",
        "keep-alive",
        "transfer-encoding",
        "te",
        "upgrade",
        "proxy-connection",
        "content-length",
        "accept-encoding",
        "if-none-match",
        "if-modified-since",
        "cookie",
      )

    private val STRIPPED_RESPONSE_HEADERS =
      setOf(
        "connection",
        "keep-alive",
        "transfer-encoding",
        "te",
        "upgrade",
        "proxy-connection",
        "set-cookie",
        "set-cookie2",
      )

    internal fun createFailClosedResponse(statusCode: Int, reasonPhrase: String): WebResourceResponse {
      return WebResourceResponse(
        "text/plain",
        "UTF-8",
        statusCode,
        reasonPhrase,
        FAIL_CLOSED_HEADERS,
        ByteArrayInputStream(EMPTY_BYTES),
      )
    }
  }
}
