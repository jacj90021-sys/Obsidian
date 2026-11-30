package com.example

import android.webkit.WebViewClient
import com.example.engine.security.AppNavigationDecision
import com.example.engine.security.HttpsOnlyBlockReason
import com.example.engine.security.HttpsUpgradeManager
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.NavigationErrorDecision
import com.example.engine.security.PageNavigationDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpsUpgradeManagerTest {

  @Test
  fun `upgrades eligible http url to https and preserves host port path query and fragment`() {
    val manager = HttpsUpgradeManager()

    val appDecision =
      manager.evaluateAppNavigation(
        tabId = "tab-1",
        url = "http://Example.COM:8443/search/items?q=hello%20world&sort=asc#results",
        mode = HttpsUpgradeMode.STANDARD,
      )
    assertTrue(appDecision is AppNavigationDecision.UpgradeToHttps)
    assertEquals(
      "https://Example.COM:8443/search/items?q=hello%20world&sort=asc#results",
      (appDecision as AppNavigationDecision.UpgradeToHttps).upgradedUrl,
    )

    val defaultPortDecision =
      manager.evaluatePageNavigation(
        tabId = "tab-2",
        url = "http://example.com:80/docs?a=1#top",
        isForMainFrame = true,
        isRedirect = false,
        method = "GET",
        mode = HttpsUpgradeMode.STANDARD,
      )
    assertTrue(defaultPortDecision is PageNavigationDecision.RedirectToHttps)
    assertEquals(
      "https://example.com/docs?a=1#top",
      (defaultPortDecision as PageNavigationDecision.RedirectToHttps).upgradedUrl,
    )
  }

  @Test
  fun `preserves https urls unchanged`() {
    val manager = HttpsUpgradeManager()
    val url = "https://example.com/account?tab=security#keys"

    val appDecision = manager.evaluateAppNavigation("tab-1", url, HttpsUpgradeMode.HTTPS_ONLY)
    assertEquals(AppNavigationDecision.Allow(url), appDecision)

    val pageDecision =
      manager.evaluatePageNavigation(
        tabId = "tab-1",
        url = url,
        isForMainFrame = true,
        isRedirect = false,
        method = "GET",
        mode = HttpsUpgradeMode.HTTPS_ONLY,
      )
    assertEquals(PageNavigationDecision.ContinueNormal, pageDecision)
  }

  @Test
  fun `excludes localhost and subdomain localhost from upgrades`() {
    val manager = HttpsUpgradeManager()
    val localUrls =
      listOf(
        "http://localhost/admin",
        "http://localhost:3000/dashboard",
        "http://app.localhost:8080/login",
        "http://dev.local.localhost./health",
      )

    localUrls.forEach { url ->
      assertEquals(
        "Expected Allow for $url",
        AppNavigationDecision.Allow(url),
        manager.evaluateAppNavigation("tab-1", url, HttpsUpgradeMode.HTTPS_ONLY),
      )
      assertEquals(
        "Expected ContinueNormal for $url",
        PageNavigationDecision.ContinueNormal,
        manager.evaluatePageNavigation("tab-1", url, true, false, "GET", HttpsUpgradeMode.HTTPS_ONLY),
      )
    }
  }

  @Test
  fun `excludes private and loopback ipv4 ranges while upgrading public ipv4`() {
    val manager = HttpsUpgradeManager()
    val excludedUrls =
      listOf(
        "http://127.0.0.1/",
        "http://127.42.0.9:8080/status",
        "http://10.0.0.1/router",
        "http://10.255.255.254/internal",
        "http://172.16.0.1/metrics",
        "http://172.31.255.10:9000/",
        "http://192.168.0.1/",
        "http://192.168.1.55:8000/home",
      )

    excludedUrls.forEach { url ->
      assertEquals(
        "Expected Allow for private IP $url",
        AppNavigationDecision.Allow(url),
        manager.evaluateAppNavigation("tab-1", url, HttpsUpgradeMode.HTTPS_ONLY),
      )
    }

    // Boundary check: 172.15.0.1 and 172.32.0.1 are public IPv4 addresses and should upgrade.
    assertTrue(
      manager.evaluateAppNavigation("tab-1", "http://172.15.0.1/", HttpsUpgradeMode.STANDARD)
        is AppNavigationDecision.UpgradeToHttps
    )
    assertTrue(
      manager.evaluateAppNavigation("tab-1", "http://172.32.0.1/", HttpsUpgradeMode.STANDARD)
        is AppNavigationDecision.UpgradeToHttps
    )
  }

  @Test
  fun `excludes ipv6 loopback ula and link local addresses while upgrading public ipv6`() {
    val manager = HttpsUpgradeManager()
    val excludedIpv6 =
      listOf(
        "http://[::1]:8080/api",
        "http://[0:0:0:0:0:0:0:1]/",
        "http://[fc00::1]/nas",
        "http://[fd12:3456:789a::1]:8443/panel",
        "http://[fe80::1]/",
        "http://[febf::1234%25eth0]/",
        "http://[::ffff:192.168.1.1]/",
      )

    excludedIpv6.forEach { url ->
      assertEquals(
        "Expected Allow for excluded IPv6 $url",
        AppNavigationDecision.Allow(url),
        manager.evaluateAppNavigation("tab-1", url, HttpsUpgradeMode.HTTPS_ONLY),
      )
    }

    val publicIpv6 = "http://[2606:4700:4700::1111]/dns-query"
    val decision = manager.evaluateAppNavigation("tab-1", publicIpv6, HttpsUpgradeMode.STANDARD)
    assertEquals(
      AppNavigationDecision.UpgradeToHttps(
        upgradedUrl = "https://[2606:4700:4700::1111]/dns-query",
        originalHttpUrl = publicIpv6,
      ),
      decision,
    )
  }

  @Test
  fun `ignores non http schemes cleanly`() {
    val manager = HttpsUpgradeManager()
    val nonHttpUrls =
      listOf(
        "intent://scan/#Intent;scheme=zxing;package=com.example;end",
        "mailto:security@example.com",
        "tel:+15550199",
        "data:text/html,<h1>Hi</h1>",
        "javascript:void(0)",
        "about:blank",
        "file:///android_asset/info.html",
      )

    nonHttpUrls.forEach { url ->
      assertEquals(
        AppNavigationDecision.Allow(url),
        manager.evaluateAppNavigation("tab-1", url, HttpsUpgradeMode.HTTPS_ONLY),
      )
      assertEquals(
        PageNavigationDecision.ContinueNormal,
        manager.evaluatePageNavigation("tab-1", url, true, false, "GET", HttpsUpgradeMode.HTTPS_ONLY),
      )
    }
  }

  @Test
  fun `prevents http to https redirect downgrade loops per mode`() {
    var now = 1_000L
    val manager = HttpsUpgradeManager(clockMs = { now })

    // Standard mode: first upgrades to HTTPS, then server 302 redirects back to HTTP -> breaks loop cleanly.
    val initialStandard =
      manager.evaluateAppNavigation("tab-std", "http://legacy.example/login", HttpsUpgradeMode.STANDARD)
    assertTrue(initialStandard is AppNavigationDecision.UpgradeToHttps)

    now += 100L
    val redirectBackStandard =
      manager.evaluatePageNavigation(
        tabId = "tab-std",
        url = "http://legacy.example/login",
        isForMainFrame = true,
        isRedirect = true,
        method = "GET",
        mode = HttpsUpgradeMode.STANDARD,
      )
    assertEquals(PageNavigationDecision.ContinueNormal, redirectBackStandard)
    assertTrue(manager.hasSessionGrantForUrl("tab-std", "http://legacy.example/login"))
    // Isolated to tab-std: tab-other still upgrades.
    assertFalse(manager.hasSessionGrantForUrl("tab-other", "http://legacy.example/login"))

    // HTTPS-Only mode: server redirect back to HTTP is blocked and warns instead of auto-downgrading.
    val initialStrict =
      manager.evaluateAppNavigation("tab-strict", "http://legacy.example/login", HttpsUpgradeMode.HTTPS_ONLY)
    assertTrue(initialStrict is AppNavigationDecision.UpgradeToHttps)

    now += 100L
    val redirectBackStrict =
      manager.evaluatePageNavigation(
        tabId = "tab-strict",
        url = "http://legacy.example/login",
        isForMainFrame = true,
        isRedirect = true,
        method = "GET",
        mode = HttpsUpgradeMode.HTTPS_ONLY,
      )
    assertTrue(redirectBackStrict is PageNavigationDecision.BlockAndWarnHttpsOnly)
    assertEquals(
      HttpsOnlyBlockReason.DOWNGRADE_REDIRECT,
      (redirectBackStrict as PageNavigationDecision.BlockAndWarnHttpsOnly).warning.reason,
    )
    assertFalse(manager.hasSessionGrantForUrl("tab-strict", "http://legacy.example/login"))
  }

  @Test
  fun `standard mode falls back only on tls connection unavailability while https only warns and requires explicit approval`() {
    val manager = HttpsUpgradeManager()

    // Standard mode: transport unavailable (ERROR_CONNECT) displays warning requiring explicit user approval
    manager.evaluateAppNavigation("tab-1", "http://http-only.example/home", HttpsUpgradeMode.STANDARD)
    val standardWarning =
      manager.onReceivedMainFrameError(
        tabId = "tab-1",
        failingUrl = "https://http-only.example/home",
        errorCode = WebViewClient.ERROR_CONNECT,
        mode = HttpsUpgradeMode.STANDARD,
      )
    assertTrue(standardWarning is NavigationErrorDecision.ShowHttpsOnlyWarning)
    assertEquals(
      HttpsOnlyBlockReason.CONNECTION_UNAVAILABLE,
      (standardWarning as NavigationErrorDecision.ShowHttpsOnlyWarning).warning.reason,
    )
    assertFalse(manager.hasSessionGrantForUrl("tab-1", "http://http-only.example/home"))

    // Explicit user approval grants session access for tab-1 + that host
    manager.allowHttpForTabSession("tab-1", "http://http-only.example/home")
    assertEquals(
      AppNavigationDecision.Allow("http://http-only.example/home"),
      manager.evaluateAppNavigation("tab-1", "http://http-only.example/home", HttpsUpgradeMode.STANDARD),
    )

    // HTTPS-Only mode: never auto-falls back; emits warning until explicit tab/session approval
    manager.evaluateAppNavigation("tab-2", "http://http-only.example/home", HttpsUpgradeMode.HTTPS_ONLY)
    val strictWarning =
      manager.onReceivedMainFrameError(
        tabId = "tab-2",
        failingUrl = "https://http-only.example/home",
        errorCode = WebViewClient.ERROR_FAILED_SSL_HANDSHAKE,
        mode = HttpsUpgradeMode.HTTPS_ONLY,
      )
    assertTrue(strictWarning is NavigationErrorDecision.ShowHttpsOnlyWarning)
    assertEquals(
      HttpsOnlyBlockReason.CONNECTION_UNAVAILABLE,
      (strictWarning as NavigationErrorDecision.ShowHttpsOnlyWarning).warning.reason,
    )
    assertFalse(manager.hasSessionGrantForUrl("tab-2", "http://http-only.example/home"))

    // Explicit user approval grants session access only for tab-2 + that host
    manager.allowHttpForTabSession("tab-2", "http://http-only.example/home")
    assertEquals(
      AppNavigationDecision.Allow("http://http-only.example/home"),
      manager.evaluateAppNavigation("tab-2", "http://http-only.example/home", HttpsUpgradeMode.HTTPS_ONLY),
    )
    assertTrue(
      manager.evaluateAppNavigation("tab-2", "http://different.example/", HttpsUpgradeMode.HTTPS_ONLY)
        is AppNavigationDecision.UpgradeToHttps
    )
  }

  @Test
  fun `never silently downgrades to http after ssl certificate error in standard mode`() {
    val manager = HttpsUpgradeManager()

    manager.evaluateAppNavigation("tab-ssl", "http://bad-cert.example/pay", HttpsUpgradeMode.STANDARD)
    manager.markSslErrorOccurred("tab-ssl", "https://bad-cert.example/pay")

    val errorDecision =
      manager.onReceivedMainFrameError(
        tabId = "tab-ssl",
        failingUrl = "https://bad-cert.example/pay",
        errorCode = WebViewClient.ERROR_FAILED_SSL_HANDSHAKE,
        mode = HttpsUpgradeMode.STANDARD,
      )
    assertEquals(NavigationErrorDecision.ReportNormalError, errorDecision)
    assertFalse(manager.hasSessionGrantForUrl("tab-ssl", "http://bad-cert.example/pay"))
  }

  @Test
  fun `does not rewrite post submissions or subframe requests`() {
    val manager = HttpsUpgradeManager()

    val postDecision =
      manager.evaluatePageNavigation(
        tabId = "tab-1",
        url = "http://form.example/submit",
        isForMainFrame = true,
        isRedirect = false,
        method = "POST",
        mode = HttpsUpgradeMode.HTTPS_ONLY,
      )
    assertEquals(PageNavigationDecision.ContinueNormal, postDecision)

    val subframeDecision =
      manager.evaluatePageNavigation(
        tabId = "tab-1",
        url = "http://embed.example/widget.html",
        isForMainFrame = false,
        isRedirect = false,
        method = "GET",
        mode = HttpsUpgradeMode.HTTPS_ONLY,
      )
    assertEquals(PageNavigationDecision.ContinueNormal, subframeDecision)
  }
}
