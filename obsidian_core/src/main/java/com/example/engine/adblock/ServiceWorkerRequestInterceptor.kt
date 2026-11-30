package com.example.engine.adblock

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.annotation.VisibleForTesting
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Seam abstracting [ServiceWorkerControllerCompat] and AndroidX WebKit feature checks so
 * Service Worker interception can be safely gated at runtime and verified in JVM/Robolectric
 * tests where Chromium's WebViewProvider boundary is absent.
 */
interface ServiceWorkerControllerBridge {
  val isServiceWorkerSupported: Boolean

  fun setServiceWorkerClient(client: ServiceWorkerClientCompat)
}

object AndroidWebKitServiceWorkerBridge : ServiceWorkerControllerBridge {
  override val isServiceWorkerSupported: Boolean
    get() =
      try {
        WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
          WebViewFeature.isFeatureSupported(
            WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST
          )
      } catch (_: Throwable) {
        false
      }

  override fun setServiceWorkerClient(client: ServiceWorkerClientCompat) {
    ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(client)
  }
}

/**
 * Process-wide Service Worker network request interceptor for Android System WebView.
 *
 * Uses a real [ServiceWorkerClientCompat] subclass (since `ServiceWorkerClientCompat` is an
 * abstract class, not an interface) and gates registration behind [WebViewFeature] checks and an
 * atomic single-install guard.
 */
object ServiceWorkerRequestInterceptor {
  private val installed = AtomicBoolean(false)

  @Volatile private var activeRuntime: AdBlockRuntime? = null
  @Volatile private var activeClient: ServiceWorkerClientCompat? = null
  @Volatile private var activeThirdPartyCookiePolicy: (String?) -> Boolean = { false }

  val isInstalled: Boolean
    get() = installed.get()

  /**
   * Installs the process-wide [ServiceWorkerClientCompat] if AndroidX WebKit Service Worker
   * interception is supported by the active WebView provider.
   *
   * Idempotent across repeated calls; if `installIfSupported` is called again after installation,
   * updates the referenced [AdBlockRuntime] and [thirdPartyCookiePolicy] without re-registering
   * duplicate clients.
   *
   * @return `true` when installed (or already installed), `false` when unsupported or unavailable.
   */
  fun installIfSupported(
    adBlockRuntime: AdBlockRuntime,
    bridge: ServiceWorkerControllerBridge = AndroidWebKitServiceWorkerBridge,
    thirdPartyCookiePolicy: (String?) -> Boolean = { false },
  ): Boolean {
    activeRuntime = adBlockRuntime
    activeThirdPartyCookiePolicy = thirdPartyCookiePolicy
    if (installed.get()) {
      return true
    }
    return try {
      if (!bridge.isServiceWorkerSupported) {
        return false
      }
      if (!installed.compareAndSet(false, true)) {
        return true
      }
      val client = createServiceWorkerClient()
      bridge.setServiceWorkerClient(client)
      activeClient = client
      true
    } catch (_: Throwable) {
      // Safe fallback when WebViewProvider is absent or rejects ServiceWorkerController init.
      installed.set(false)
      false
    }
  }

  /**
   * Evaluates a Service Worker subresource / fetch request through the shared
   * [WebViewRequestInterceptor.evaluateInterception] pipeline so blocking, [SurrogateResponseBuilder],
   * and validated `$removeparam` (`rewrittenUrl`) decisions obey identical rules and security gates.
   *
   * Because Android's [ServiceWorkerClientCompat.shouldInterceptRequest] is process-global and
   * omits `WebView`/`tabId` binding, `topLevelPageUrl` is `null` and source context is resolved
   * from `Referer` or `Origin` headers (with missing-context first-party confirmation preventing
   * false `$third-party` blocks or `$third-party,removeparam` rewrites when headers are absent).
   */
  fun evaluateServiceWorkerInterception(
    adBlockRuntime: AdBlockRuntime?,
    request: WebResourceRequest?,
  ): WebViewRequestInterceptor.RequestInterceptionDecision {
    return WebViewRequestInterceptor.evaluateInterception(
      adBlockRuntime = adBlockRuntime,
      request = request,
      topLevelPageUrl = null,
    )
  }

  /**
   * Executes a Service Worker subresource / fetch request through the shared
   * [WebViewRequestInterceptor.interceptRequest] pipeline, handling blocking,
   * [SurrogateResponseBuilder] responses, and actual `$removeparam` HTTP(S) transport rewriting
   * for eligible `GET`/`HEAD` requests.
   */
  fun evaluateServiceWorkerRequest(
    adBlockRuntime: AdBlockRuntime?,
    request: WebResourceRequest?,
    transport: SubresourceTransport? = null,
    thirdPartyCookiePolicy: ((String?) -> Boolean)? = null,
  ): WebResourceResponse? {
    val effectiveCookiePolicy = thirdPartyCookiePolicy ?: activeThirdPartyCookiePolicy
    return if (transport != null) {
      WebViewRequestInterceptor.interceptRequest(
        adBlockRuntime = adBlockRuntime,
        request = request,
        topLevelPageUrl = null,
        transport = transport,
        thirdPartyCookiePolicy = effectiveCookiePolicy,
      )
    } else {
      WebViewRequestInterceptor.interceptRequest(
        adBlockRuntime = adBlockRuntime,
        request = request,
        topLevelPageUrl = null,
        thirdPartyCookiePolicy = effectiveCookiePolicy,
      )
    }
  }

  private fun createServiceWorkerClient(): ServiceWorkerClientCompat {
    return object : ServiceWorkerClientCompat() {
      override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
        return evaluateServiceWorkerRequest(activeRuntime, request)
      }
    }
  }

  @VisibleForTesting
  fun createClientForTest(adBlockRuntime: AdBlockRuntime): ServiceWorkerClientCompat {
    activeRuntime = adBlockRuntime
    return createServiceWorkerClient()
  }

  @VisibleForTesting
  fun resetForTest() {
    installed.set(false)
    activeClient = null
    activeRuntime = null
    activeThirdPartyCookiePolicy = { false }
  }
}
