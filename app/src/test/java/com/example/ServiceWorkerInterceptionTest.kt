package com.example

import android.net.Uri
import android.webkit.WebResourceRequest
import androidx.webkit.ServiceWorkerClientCompat
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.ServiceWorkerControllerBridge
import com.example.engine.adblock.ServiceWorkerRequestInterceptor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ServiceWorkerInterceptionTest {

  private class RecordingServiceWorkerBridge(
    override val isServiceWorkerSupported: Boolean,
    private val throwOnSet: Boolean = false,
  ) : ServiceWorkerControllerBridge {
    val registeredClients = mutableListOf<ServiceWorkerClientCompat>()

    override fun setServiceWorkerClient(client: ServiceWorkerClientCompat) {
      if (throwOnSet) {
        throw UnsupportedOperationException("Simulated WebView provider failure")
      }
      registeredClients.add(client)
    }
  }

  private class FakeSwRequest(
    private val rawUrl: String,
    private val mainFrame: Boolean = false,
    private val headers: Map<String, String> = emptyMap(),
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)
    override fun isForMainFrame(): Boolean = mainFrame
    override fun isRedirect(): Boolean = false
    override fun hasGesture(): Boolean = false
    override fun getMethod(): String = "GET"
    override fun getRequestHeaders(): Map<String, String> = headers
  }

  @Before
  fun setUp() {
    ServiceWorkerRequestInterceptor.resetForTest()
  }

  @After
  fun tearDown() {
    ServiceWorkerRequestInterceptor.resetForTest()
  }

  @Test
  fun `android bridge fails open safely in Robolectric without throwing`() {
    val runtime = AdBlockRuntime()
    try {
      val installed = ServiceWorkerRequestInterceptor.installIfSupported(runtime)
      assertFalse(installed)
      assertFalse(ServiceWorkerRequestInterceptor.isInstalled)
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `supported bridge registers genuine ServiceWorkerClientCompat subclass once idempotently`() {
    val runtime = AdBlockRuntime()
    val bridge = RecordingServiceWorkerBridge(isServiceWorkerSupported = true)
    try {
      assertTrue(ServiceWorkerRequestInterceptor.installIfSupported(runtime, bridge))
      assertTrue(ServiceWorkerRequestInterceptor.isInstalled)
      assertEquals(1, bridge.registeredClients.size)

      // Calling installIfSupported repeatedly must NOT register duplicate ServiceWorkerClients.
      assertTrue(ServiceWorkerRequestInterceptor.installIfSupported(runtime, bridge))
      assertEquals(1, bridge.registeredClients.size)

      val client = bridge.registeredClients.first()
      assertFalse(java.lang.reflect.Proxy.isProxyClass(client.javaClass))
      assertEquals(ServiceWorkerClientCompat::class.java, client.javaClass.superclass)

      // Client safely evaluates main-frame, non-HTTP, and uninitialized requests without crashing.
      assertNull(client.shouldInterceptRequest(FakeSwRequest("https://app.example.org/sw.js", mainFrame = true)))
      assertNull(client.shouldInterceptRequest(FakeSwRequest("data:text/plain,ok")))
      assertNull(
        client.shouldInterceptRequest(
          FakeSwRequest(
            rawUrl = "https://cdn.example.org/chunk.js",
            headers = mapOf("Origin" to "https://app.example.org"),
          )
        )
      )
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `unsupported feature flag or provider exception resets installed state safely`() {
    val runtime = AdBlockRuntime()
    try {
      val unsupportedBridge = RecordingServiceWorkerBridge(isServiceWorkerSupported = false)
      assertFalse(ServiceWorkerRequestInterceptor.installIfSupported(runtime, unsupportedBridge))
      assertFalse(ServiceWorkerRequestInterceptor.isInstalled)
      assertTrue(unsupportedBridge.registeredClients.isEmpty())

      val throwingBridge =
        RecordingServiceWorkerBridge(isServiceWorkerSupported = true, throwOnSet = true)
      assertFalse(ServiceWorkerRequestInterceptor.installIfSupported(runtime, throwingBridge))
      assertFalse(ServiceWorkerRequestInterceptor.isInstalled)

      // Subsequent retry with a working bridge succeeds cleanly.
      val workingBridge = RecordingServiceWorkerBridge(isServiceWorkerSupported = true)
      assertTrue(ServiceWorkerRequestInterceptor.installIfSupported(runtime, workingBridge))
      assertTrue(ServiceWorkerRequestInterceptor.isInstalled)
      assertNotNull(workingBridge.registeredClients.singleOrNull())
    } finally {
      runtime.shutdown()
    }
  }
}
