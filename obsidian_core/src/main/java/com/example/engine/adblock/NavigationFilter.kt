package com.example.engine.adblock

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.VisibleForTesting
import java.net.URISyntaxException
import java.util.Locale

@VisibleForTesting
sealed class MainFrameNavigationDecision {
  data class Allow(
    val effectiveUrl: String,
    val rewrittenFromUrl: String? = null,
    val decision: AdBlockDecision? = null,
    val documentExempt: Boolean = false,
  ) : MainFrameNavigationDecision()

  data class Block(
    val blockedUrl: String,
    val sourceUrl: String,
    val matchedFilter: String?,
    val important: Boolean,
    val blockedByPopupRule: Boolean = false,
  ) : MainFrameNavigationDecision()

  data class ExternalScheme(
    val rawUrl: String,
    val scheme: String,
  ) : MainFrameNavigationDecision()

  data class InternalWebScheme(
    val rawUrl: String,
    val scheme: String,
  ) : MainFrameNavigationDecision()

  data class BlockUnsafeScheme(
    val rawUrl: String,
    val scheme: String,
  ) : MainFrameNavigationDecision()
}

@VisibleForTesting
sealed class ExternalSchemeLaunchResult {
  data object LaunchedExternalApp : ExternalSchemeLaunchResult()
  data class LoadFallbackHttpUrl(val url: String) : ExternalSchemeLaunchResult()
  data class BlockedFallbackHttpUrl(val blocked: MainFrameNavigationDecision.Block) :
    ExternalSchemeLaunchResult()
  data object HandledNoAppAvailable : ExternalSchemeLaunchResult()
}

/**
 * Evaluates top-level WebView navigations, popup targets, `$document` / `$doc` document-level
 * rules, `$removeparam` clean-URL rewrites on `GET` navigations, and external application URI
 * schemes (`intent:`, `market:`, `mailto:`, `tel:`, `sms:`, `geo:`) without routing main-frame
 * HTML pages through the P15 subresource transport.
 *
 * CSP scope note: Android System WebView's `shouldOverrideUrlLoading` / `shouldInterceptRequest`
 * APIs do not support injecting synthetic HTTP `Content-Security-Policy` headers onto native
 * main-frame responses without proxying all HTML traffic. Meta-enforceable `$csp` rules are
 * applied via [CspRuleIndex] + `DOCUMENT_START_SCRIPT` (`CosmeticInjectionController`), while
 * HTTP-header-only directives (`frame-ancestors`, `sandbox`) remain unsupported without proxying.
 */
@VisibleForTesting
object NavigationFilter {
  private val SCHEME_WITH_COLON_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):.*")
  private val UNSAFE_NAVIGATION_SCHEMES = setOf("javascript", "data", "blob", "vbscript")
  private val INTERNAL_WEB_SCHEMES = setOf("about", "file")

  fun extractScheme(url: String?): String? {
    val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val colonMatch = SCHEME_WITH_COLON_REGEX.matchEntire(trimmed) ?: return null
    val scheme = colonMatch.groupValues[1].lowercase(Locale.US)
    // Guard against mistaking host:port (e.g. "localhost:3000") for a URI scheme
    val afterColon = trimmed.substring(scheme.length + 1)
    if (!afterColon.startsWith("//") && afterColon.isNotEmpty() && afterColon[0].isDigit()) {
      // Only treat numeric-initial strings as opaque URIs for explicit tel/sms/geo schemes
      if (scheme !in setOf("tel", "sms", "geo")) {
        return null
      }
    }
    return scheme
  }

  fun isHttpScheme(url: String?): Boolean {
    val scheme = extractScheme(url) ?: return false
    return scheme == "http" || scheme == "https"
  }

  fun evaluateNavigation(
    adBlockRuntime: AdBlockRuntime?,
    targetUrl: String?,
    sourceUrl: String? = null,
    method: String = "GET",
    headers: Map<String, String>? = null,
    isPopup: Boolean = false,
  ): MainFrameNavigationDecision {
    val url = targetUrl?.trim()?.takeIf { it.isNotEmpty() }
      ?: return MainFrameNavigationDecision.Allow(effectiveUrl = "")

    val scheme = extractScheme(url)
      ?: return MainFrameNavigationDecision.BlockUnsafeScheme(rawUrl = url, scheme = "")

    if (scheme in INTERNAL_WEB_SCHEMES) {
      if (isPopup && scheme == "file") {
        return MainFrameNavigationDecision.BlockUnsafeScheme(rawUrl = url, scheme = scheme)
      }
      return MainFrameNavigationDecision.InternalWebScheme(rawUrl = url, scheme = scheme)
    }

    if (scheme in UNSAFE_NAVIGATION_SCHEMES) {
      return MainFrameNavigationDecision.BlockUnsafeScheme(rawUrl = url, scheme = scheme)
    }

    if (scheme != "http" && scheme != "https") {
      return MainFrameNavigationDecision.ExternalScheme(rawUrl = url, scheme = scheme)
    }

    if (adBlockRuntime == null || !adBlockRuntime.globalEnabled || !adBlockRuntime.isInitialized) {
      return MainFrameNavigationDecision.Allow(effectiveUrl = url)
    }

    val effectiveSource =
      WebViewRequestInterceptor.resolveSourceUrl(
        topLevelPageUrl = sourceUrl,
        headers = headers,
      )
    val forceThirdPartyContext =
      effectiveSource.isEmpty() &&
        RequestClassifier.findHeaderIgnoreCase(headers, "Sec-Fetch-Site")
          ?.trim()
          ?.equals("cross-site", ignoreCase = true) == true

    val normalizedMethod = method.trim().uppercase(Locale.US).ifEmpty { "GET" }
    val evalResult =
      adBlockRuntime.tryEvaluateMainFrameNavigation(
        url = url,
        sourceUrl = effectiveSource,
        method = normalizedMethod,
        isPopup = isPopup,
        forceThirdPartyContext = forceThirdPartyContext,
      ) ?: return MainFrameNavigationDecision.Allow(effectiveUrl = url)

    val decision = evalResult.decision
    if (decision.matched) {
      return MainFrameNavigationDecision.Block(
        blockedUrl = url,
        sourceUrl = effectiveSource,
        matchedFilter = decision.matchedFilter,
        important = decision.important,
        blockedByPopupRule = evalResult.blockedByPopupRule,
      )
    }

    if (normalizedMethod == "GET") {
      val validatedRewrite = WebViewRequestInterceptor.resolveValidatedRewrite(url, decision)
      if (validatedRewrite != null) {
        return MainFrameNavigationDecision.Allow(
          effectiveUrl = validatedRewrite.url,
          rewrittenFromUrl = url,
          decision = decision,
          documentExempt = evalResult.documentExempt,
        )
      }
    }

    return MainFrameNavigationDecision.Allow(
      effectiveUrl = url,
      rewrittenFromUrl = null,
      decision = decision,
      documentExempt = evalResult.documentExempt,
    )
  }

  /**
   * Safely handles external application links (`intent:`, `market:`, `mailto:`, `tel:`, etc.):
   * - Strips component/selector/permission-grant flags from parsed `intent:` URIs.
   * - Evaluates any HTTP(S) `browser_fallback_url` through [evaluateNavigation] if no external
   *   application can handle the intent, preventing blocked ad fallback URLs from bypassing P17.
   */
  fun handleExternalScheme(
    context: Context,
    rawUrl: String,
    scheme: String,
    adBlockRuntime: AdBlockRuntime?,
    sourceUrl: String?,
    isPopup: Boolean,
    activityLauncher: (Context, Intent) -> Unit = { ctx, intent -> ctx.startActivity(intent) },
  ): ExternalSchemeLaunchResult {
    if (scheme == "intent") {
      val parsed =
        try {
          Intent.parseUri(rawUrl, Intent.URI_INTENT_SCHEME)
        } catch (_: URISyntaxException) {
          return ExternalSchemeLaunchResult.HandledNoAppAvailable
        }
      val fallbackUrl =
        parsed.getStringExtra("browser_fallback_url")?.trim()?.takeIf { isHttpScheme(it) }
      parsed.component = null
      parsed.selector = null
      parsed.removeExtra("browser_fallback_url")
      parsed.flags =
        (parsed.flags and
          (Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION).inv()) or
          Intent.FLAG_ACTIVITY_NEW_TASK
      if (parsed.categories == null || !parsed.categories.contains(Intent.CATEGORY_BROWSABLE)) {
        parsed.addCategory(Intent.CATEGORY_BROWSABLE)
      }

      return try {
        activityLauncher(context, parsed)
        ExternalSchemeLaunchResult.LaunchedExternalApp
      } catch (_: ActivityNotFoundException) {
        resolveIntentFallback(fallbackUrl, adBlockRuntime, sourceUrl, isPopup)
      } catch (_: SecurityException) {
        resolveIntentFallback(fallbackUrl, adBlockRuntime, sourceUrl, isPopup)
      }
    }

    val uri =
      try {
        Uri.parse(rawUrl)
      } catch (_: Exception) {
        return ExternalSchemeLaunchResult.HandledNoAppAvailable
      }
    val intent =
      Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    return try {
      activityLauncher(context, intent)
      ExternalSchemeLaunchResult.LaunchedExternalApp
    } catch (_: ActivityNotFoundException) {
      ExternalSchemeLaunchResult.HandledNoAppAvailable
    } catch (_: SecurityException) {
      ExternalSchemeLaunchResult.HandledNoAppAvailable
    }
  }

  private fun resolveIntentFallback(
    fallbackUrl: String?,
    adBlockRuntime: AdBlockRuntime?,
    sourceUrl: String?,
    isPopup: Boolean,
  ): ExternalSchemeLaunchResult {
    if (fallbackUrl == null || !isHttpScheme(fallbackUrl)) {
      return ExternalSchemeLaunchResult.HandledNoAppAvailable
    }
    return when (
      val nav =
        evaluateNavigation(
          adBlockRuntime = adBlockRuntime,
          targetUrl = fallbackUrl,
          sourceUrl = sourceUrl,
          method = "GET",
          isPopup = isPopup,
        )
    ) {
      is MainFrameNavigationDecision.Allow ->
        ExternalSchemeLaunchResult.LoadFallbackHttpUrl(nav.effectiveUrl)
      is MainFrameNavigationDecision.Block ->
        ExternalSchemeLaunchResult.BlockedFallbackHttpUrl(nav)
      else -> ExternalSchemeLaunchResult.HandledNoAppAvailable
    }
  }
}
