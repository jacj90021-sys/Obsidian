package com.example.engine.adblock

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

sealed class FilterListFetchResult {
  data class Downloaded(
    val bytes: ByteArray,
    val etag: String?,
    val lastModified: String?,
  ) : FilterListFetchResult()

  data class NotModified(
    val etag: String?,
    val lastModified: String?,
  ) : FilterListFetchResult()

  data class Failed(
    val reason: String,
    val httpStatusCode: Int? = null,
    val retryable: Boolean = true,
  ) : FilterListFetchResult()
}

interface FilterListTransport {
  suspend fun fetch(
    sourceUrl: String,
    ifNoneMatch: String? = null,
    ifModifiedSince: String? = null,
    maxBytes: Long = FilterListValidator.MAX_LIST_SIZE_BYTES,
  ): FilterListFetchResult
}

/**
 * HTTPS-only [HttpURLConnection] transport enforcing connect/read timeouts, bounded streaming size,
 * explicit HTTP status checks, conditional 304 support, HTTPS-only redirects, and coroutine
 * cancellation.
 */
class HttpsFilterListTransport(
  private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
  private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
  private val allowInsecureHttpForTest: Boolean = false,
) : FilterListTransport {

  override suspend fun fetch(
    sourceUrl: String,
    ifNoneMatch: String?,
    ifModifiedSince: String?,
    maxBytes: Long,
  ): FilterListFetchResult {
    var currentUrl = sourceUrl.trim()
    if (!isAllowedUrl(currentUrl)) {
      return FilterListFetchResult.Failed(
        reason = "Rejected non-HTTPS filter list URL: $sourceUrl",
        retryable = false,
      )
    }

    var redirects = 0
    while (redirects <= MAX_REDIRECTS) {
      currentCoroutineContext().ensureActive()
      val connection =
        try {
          (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            requestMethod = "GET"
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "text/plain, */*;q=0.8")
            if (!ifNoneMatch.isNullOrBlank()) {
              setRequestProperty("If-None-Match", ifNoneMatch)
            }
            if (!ifModifiedSince.isNullOrBlank()) {
              setRequestProperty("If-Modified-Since", ifModifiedSince)
            }
          }
        } catch (e: IOException) {
          return FilterListFetchResult.Failed(
            reason = "Invalid or unreachable URL: ${e.message ?: e.javaClass.simpleName}",
            retryable = false,
          )
        }

      try {
        val statusCode = connection.responseCode
        val etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
        val lastModified = connection.getHeaderField("Last-Modified")?.takeIf { it.isNotBlank() }

        if (statusCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
          return FilterListFetchResult.NotModified(etag = etag, lastModified = lastModified)
        }

        if (statusCode in REDIRECT_STATUS_CODES) {
          val location = connection.getHeaderField("Location")?.trim()
          if (location.isNullOrEmpty()) {
            return FilterListFetchResult.Failed(
              reason = "Redirect HTTP $statusCode missing Location header.",
              httpStatusCode = statusCode,
              retryable = false,
            )
          }
          val resolved = URL(URL(currentUrl), location).toString()
          if (!isAllowedUrl(resolved)) {
            return FilterListFetchResult.Failed(
              reason = "Rejected redirect to non-HTTPS URL: $resolved",
              httpStatusCode = statusCode,
              retryable = false,
            )
          }
          currentUrl = resolved
          redirects += 1
          continue
        }

        if (statusCode != HttpURLConnection.HTTP_OK) {
          val retryable = statusCode >= 500 || statusCode == 429 || statusCode == 408
          return FilterListFetchResult.Failed(
            reason = "Unexpected HTTP status $statusCode",
            httpStatusCode = statusCode,
            retryable = retryable,
          )
        }

        val declaredLength = connection.contentLengthLong
        if (declaredLength > maxBytes) {
          return FilterListFetchResult.Failed(
            reason = "Content-Length exceeds limit ($declaredLength > $maxBytes bytes).",
            httpStatusCode = statusCode,
            retryable = false,
          )
        }

        val stream = connection.inputStream
        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream(if (declaredLength > 0L) declaredLength.toInt() else 65536)
        var totalRead = 0L
        stream.use { input ->
          while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read == -1) break
            totalRead += read.toLong()
            if (totalRead > maxBytes) {
              return FilterListFetchResult.Failed(
                reason = "Response stream exceeded maximum allowed size ($maxBytes bytes).",
                httpStatusCode = statusCode,
                retryable = false,
              )
            }
            output.write(buffer, 0, read)
          }
        }
        return FilterListFetchResult.Downloaded(
          bytes = output.toByteArray(),
          etag = etag,
          lastModified = lastModified,
        )
      } catch (ce: CancellationException) {
        throw ce
      } catch (ste: SocketTimeoutException) {
        return FilterListFetchResult.Failed(
          reason = "Download timed out: ${ste.message ?: "timeout"}",
          retryable = true,
        )
      } catch (ioe: IOException) {
        return FilterListFetchResult.Failed(
          reason = "Network error: ${ioe.message ?: ioe.javaClass.simpleName}",
          retryable = true,
        )
      } finally {
        connection.disconnect()
      }
    }

    return FilterListFetchResult.Failed(
      reason = "Exceeded maximum redirect limit ($MAX_REDIRECTS).",
      retryable = false,
    )
  }

  private fun isAllowedUrl(url: String): Boolean {
    val idx = url.indexOf("://")
    if (idx <= 0) return false
    val scheme = url.substring(0, idx).lowercase(Locale.US)
    if (scheme == "https") return true
    if (allowInsecureHttpForTest && scheme == "http") {
      val host = RequestClassifier.extractNormalizedHost(url)
      return host == "127.0.0.1" || host == "localhost" || host == "::1"
    }
    return false
  }

  companion object {
    const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
    const val DEFAULT_READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 3
    private const val USER_AGENT = "ObsidianBrowser/1.0"
    private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
  }
}
