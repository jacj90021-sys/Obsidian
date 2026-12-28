package com.example.engine.security

import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.RequestClassifier
import java.util.Locale

@VisibleForTesting
data class SetCookieValidation(
  val allowed: Boolean,
  val sanitizedHeader: String? = null,
  val rejectionReason: String? = null,
)

/**
 * Validates and hardens HTTP `Set-Cookie` headers received through selective subresource rewrite
 * transport without breaking first-party sessions or user-permitted site logins:
 * - Blocks all third-party `Set-Cookie` headers unless third-party cookies are permitted for the page.
 * - Rejects malformed control bytes / CR-LF injection.
 * - Rejects `SameSite=None` without `Secure` or on non-HTTPS origins.
 * - Rejects `__Secure-` / `__Host-` prefix violations.
 * - Rejects bare public-suffix `Domain=` cookies (e.g. `Domain=co.uk`, `Domain=com`) and
 *   cross-registrable-domain `Domain=` spoofing.
 */
@VisibleForTesting
object CookieHardeningPolicy {
  private const val MAX_SET_COOKIE_LENGTH = 4096

  fun evaluateSetCookie(
    requestUrl: String,
    sourceUrl: String,
    rawSetCookie: String?,
    allowThirdPartyCookiesForSource: Boolean,
  ): SetCookieValidation {
    if (rawSetCookie.isNullOrBlank()) {
      return SetCookieValidation(allowed = false, rejectionReason = "Empty Set-Cookie header")
    }
    if (rawSetCookie.length > MAX_SET_COOKIE_LENGTH) {
      return SetCookieValidation(allowed = false, rejectionReason = "Oversized Set-Cookie header")
    }
    for (ch in rawSetCookie) {
      if (ch == '\r' || ch == '\n' || ch.code == 0 || (ch.code < 0x20 && ch != '\t')) {
        return SetCookieValidation(allowed = false, rejectionReason = "Control char in Set-Cookie")
      }
    }

    val party = RequestClassifier.classifyParty(requestUrl, sourceUrl)
    if (party != PartyRelationship.FIRST_PARTY && !allowThirdPartyCookiesForSource) {
      return SetCookieValidation(
        allowed = false,
        rejectionReason = "Blocked cross-site Set-Cookie ($party)",
      )
    }

    val reqHost = RequestClassifier.extractNormalizedHost(requestUrl)
      ?: return SetCookieValidation(allowed = false, rejectionReason = "Invalid request host")
    val isHttps = requestUrl.trim().lowercase(Locale.US).startsWith("https://")

    val parts = rawSetCookie.split(';')
    val nameValue = parts.firstOrNull()?.trim().orEmpty()
    val eqIdx = nameValue.indexOf('=')
    if (eqIdx <= 0) {
      return SetCookieValidation(allowed = false, rejectionReason = "Missing cookie name=value")
    }
    val cookieName = nameValue.substring(0, eqIdx).trim()
    if (cookieName.isEmpty()) {
      return SetCookieValidation(allowed = false, rejectionReason = "Empty cookie name")
    }

    var hasSecure = false
    var sameSiteValue: String? = null
    var domainAttr: String? = null
    var pathAttr: String? = null

    for (i in 1 until parts.size) {
      val attr = parts[i].trim()
      if (attr.isEmpty()) continue
      val attrEq = attr.indexOf('=')
      val attrName = (if (attrEq >= 0) attr.substring(0, attrEq) else attr).trim().lowercase(Locale.US)
      val attrVal = if (attrEq >= 0) attr.substring(attrEq + 1).trim() else ""
      when (attrName) {
        "secure" -> hasSecure = true
        "samesite" -> sameSiteValue = attrVal.lowercase(Locale.US)
        "domain" -> domainAttr = attrVal
        "path" -> pathAttr = attrVal
      }
    }

    if (sameSiteValue == "none" && (!hasSecure || !isHttps)) {
      return SetCookieValidation(
        allowed = false,
        rejectionReason = "Rejected SameSite=None cookie without Secure HTTPS",
      )
    }

    if (cookieName.startsWith("__Secure-") && (!hasSecure || !isHttps)) {
      return SetCookieValidation(
        allowed = false,
        rejectionReason = "Rejected __Secure- cookie without Secure HTTPS",
      )
    }

    if (cookieName.startsWith("__Host-") &&
      (!hasSecure || !isHttps || domainAttr != null || pathAttr != "/")
    ) {
      return SetCookieValidation(
        allowed = false,
        rejectionReason = "Rejected malformed __Host- cookie prefix attributes",
      )
    }

    if (domainAttr != null) {
      val cleanDomain = domainAttr.trim().trimStart('.').lowercase(Locale.US)
      if (cleanDomain.isEmpty()) {
        return SetCookieValidation(allowed = false, rejectionReason = "Empty Domain attribute")
      }
      // Reject public-suffix cookie tossing and mismatched domains
      if (reqHost != cleanDomain && !reqHost.endsWith(".$cleanDomain")) {
        return SetCookieValidation(
          allowed = false,
          rejectionReason = "Domain attribute mismatch ($cleanDomain vs $reqHost)",
        )
      }
      val domainReg = RequestClassifier.extractRegistrableDomain(cleanDomain)
      val hostReg = RequestClassifier.extractRegistrableDomain(reqHost)
      if (cleanDomain != reqHost && (domainReg == null || hostReg == null || domainReg != hostReg)) {
        return SetCookieValidation(
          allowed = false,
          rejectionReason = "Rejected public-suffix or cross-site Domain cookie ($cleanDomain)",
        )
      }
    }

    return SetCookieValidation(allowed = true, sanitizedHeader = rawSetCookie.trim())
  }
}

/**
 * Abstracts AndroidX WebKit (`1.18.0`) privacy-hardening and `MULTI_PROFILE` storage isolation APIs
 * so WebView APK feature availability is detected honestly at runtime and tested cleanly in JVM tests.
 */
interface WebViewPrivacyBridge {
  val isAttributionBehaviorSupported: Boolean
  val isPaymentRequestSupported: Boolean
  val isMultiProfileSupported: Boolean

  fun disableAttributionReporting(webSettings: WebSettings): Boolean
  fun disablePaymentRequestAndInstruments(webSettings: WebSettings): Boolean
  fun attachPrivateProfile(webView: WebView, profileName: String): Boolean
  fun clearAndDeletePrivateProfile(profileName: String): Boolean
  fun getProfileCookieManager(profileName: String): CookieManager? = null
  fun getAllProfileNames(): Set<String> = emptySet()
}

object AndroidWebKitPrivacyBridge : WebViewPrivacyBridge {
  override val isAttributionBehaviorSupported: Boolean
    get() =
      try {
        WebViewFeature.isFeatureSupported(WebViewFeature.ATTRIBUTION_REGISTRATION_BEHAVIOR)
      } catch (_: Throwable) {
        false
      }

  override val isPaymentRequestSupported: Boolean
    get() =
      try {
        WebViewFeature.isFeatureSupported(WebViewFeature.PAYMENT_REQUEST)
      } catch (_: Throwable) {
        false
      }

  override val isMultiProfileSupported: Boolean
    get() =
      try {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
      } catch (_: Throwable) {
        false
      }

  override fun disableAttributionReporting(webSettings: WebSettings): Boolean {
    if (!isAttributionBehaviorSupported) return false
    return try {
      WebSettingsCompat.setAttributionRegistrationBehavior(
        webSettings,
        WebSettingsCompat.ATTRIBUTION_BEHAVIOR_DISABLED,
      )
      true
    } catch (_: Throwable) {
      false
    }
  }

  override fun disablePaymentRequestAndInstruments(webSettings: WebSettings): Boolean {
    if (!isPaymentRequestSupported) return false
    return try {
      WebSettingsCompat.setPaymentRequestEnabled(webSettings, false)
      WebSettingsCompat.setHasEnrolledInstrumentEnabled(webSettings, false)
      true
    } catch (_: Throwable) {
      false
    }
  }

  override fun attachPrivateProfile(webView: WebView, profileName: String): Boolean {
    if (!isMultiProfileSupported || !PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)) {
      return false
    }
    return try {
      val store = ProfileStore.getInstance()
      val profile = store.getOrCreateProfile(profileName)
      WebViewCompat.setProfile(webView, profile.name)
      try {
        profile.cookieManager.setAcceptThirdPartyCookies(webView, false)
      } catch (_: Throwable) {
      }
      true
    } catch (_: Throwable) {
      false
    }
  }

  override fun getProfileCookieManager(profileName: String): CookieManager? {
    if (!isMultiProfileSupported || !PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)) {
      return null
    }
    return try {
      ProfileStore.getInstance().getProfile(profileName)?.cookieManager
    } catch (_: Throwable) {
      null
    }
  }

  override fun getAllProfileNames(): Set<String> {
    if (!isMultiProfileSupported) return emptySet()
    return try {
      ProfileStore.getInstance().getAllProfileNames().toSet()
    } catch (_: Throwable) {
      emptySet()
    }
  }

  override fun clearAndDeletePrivateProfile(profileName: String): Boolean {
    if (!isMultiProfileSupported) return false
    if (profileName == Profile.DEFAULT_PROFILE_NAME || !PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)) {
      return false
    }
    return try {
      val store = ProfileStore.getInstance()
      val profile = store.getProfile(profileName) ?: return true
      val cm: CookieManager = profile.cookieManager
      cm.removeAllCookies(null)
      cm.flush()
      try {
        profile.webStorage.deleteAllData()
      } catch (_: Throwable) {
      }
      try {
        profile.geolocationPermissions.clearAll()
      } catch (_: Throwable) {
      }
      val deleted = store.deleteProfile(profileName)
      if (!deleted) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
          {
            try {
              ProfileStore.getInstance().deleteProfile(profileName)
            } catch (_: Throwable) {
            }
          },
          250L,
        )
      }
      deleted
    } catch (_: Throwable) {
      android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
        {
          try {
            ProfileStore.getInstance().deleteProfile(profileName)
          } catch (_: Throwable) {
          }
        },
        250L,
      )
      false
    }
  }

  fun privateProfileNameForTab(tabId: String): String =
    "${PrivateSessionCoordinator.PRIVATE_PROFILE_PREFIX}$tabId"
}
