package com.example.engine

import android.content.Context

data class EngineSelectionResult(
  val controller: BrowserEngineController,
  val chromiumAvailability: ChromiumRuntimeAvailability,
)

object ChromiumEngineLoader {
  const val EXPECTED_FACTORY_CLASS = "com.obsidian.chromium.ObsidianChromiumEngineFactory"
  const val PINNED_CHROMIUM_VERSION = "147.0.7727.137"

  fun resolveEngine(
    context: Context,
    webViewFallback: WebViewController,
    classLoader: ClassLoader = ChromiumEngineLoader::class.java.classLoader ?: context.classLoader,
    factoryClassName: String = EXPECTED_FACTORY_CLASS,
  ): EngineSelectionResult {
    val factoryClass =
      try {
        Class.forName(factoryClassName, false, classLoader)
      } catch (_: ClassNotFoundException) {
        val status =
          ChromiumRuntimeAvailability.ArtifactNotBundled(
            expectedFactoryClass = factoryClassName,
            reason =
              "Chromium $PINNED_CHROMIUM_VERSION runtime is unbuilt and unavailable in this APK; using OBSIDIAN WebView engine.",
          )
        return EngineSelectionResult(
          controller = WebViewEngineAdapter(webViewFallback, status),
          chromiumAvailability = status,
        )
      } catch (t: Throwable) {
        val status =
          ChromiumRuntimeAvailability.InitializationFailed(
            expectedFactoryClass = factoryClassName,
            errorClass = t::class.java.name,
            message = t.message ?: "Failed to resolve Chromium engine factory class.",
          )
        return EngineSelectionResult(
          controller = WebViewEngineAdapter(webViewFallback, status),
          chromiumAvailability = status,
        )
      }

    return try {
      val instance = factoryClass.getDeclaredConstructor().newInstance()
      val provider =
        instance as? ChromiumEngineProviderFactory
          ?: throw IllegalStateException(
            "$factoryClassName does not implement ChromiumEngineProviderFactory"
          )
      val chromiumController =
        provider.createEngine(context)
          ?: throw IllegalStateException("$factoryClassName returned null engine controller")
      EngineSelectionResult(
        controller = chromiumController,
        chromiumAvailability = chromiumController.capabilities.chromiumAvailability,
      )
    } catch (t: Throwable) {
      val status =
        ChromiumRuntimeAvailability.InitializationFailed(
          expectedFactoryClass = factoryClassName,
          errorClass = t::class.java.name,
          message = t.message ?: "Chromium engine initialization failed cleanly.",
        )
      EngineSelectionResult(
        controller = WebViewEngineAdapter(webViewFallback, status),
        chromiumAvailability = status,
      )
    }
  }
}
