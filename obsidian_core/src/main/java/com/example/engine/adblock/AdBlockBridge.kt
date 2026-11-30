package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Minimal JNI bridge to the native `libobsidian_adblock.so` library wrapping upstream
 * `brave/adblock-rust`.
 */
object AdBlockBridge {
  private const val LIBRARY_NAME = "obsidian_adblock"

  @Volatile private var libraryLoaded: Boolean = false

  val isLibraryLoaded: Boolean
    get() = libraryLoaded

  fun ensureLoaded() {
    if (libraryLoaded) return
    synchronized(this) {
      if (!libraryLoaded) {
        System.loadLibrary(LIBRARY_NAME)
        libraryLoaded = true
      }
    }
  }

  @VisibleForTesting
  fun loadFromPathForTest(absolutePath: String) {
    if (libraryLoaded) return
    synchronized(this) {
      if (!libraryLoaded) {
        System.load(absolutePath)
        libraryLoaded = true
      }
    }
  }

  fun createEngine(rulesText: String): NativeAdBlockEngine {
    require(rulesText.isNotBlank()) { "Filter rules must not be empty or blank." }
    ensureLoaded()
    val handle = nativeCreateEngine(rulesText)
    check(handle != 0L) { "Failed to initialize native adblock engine." }
    return NativeAdBlockEngine(handle)
  }

  internal fun checkNetworkRequest(
    handle: Long,
    url: String,
    sourceUrl: String,
    requestType: String,
    method: String = "GET",
  ): AdBlockDecision {
    val raw =
      nativeCheckNetworkRequest(handle, url, sourceUrl, requestType, method)
        ?: return AdBlockDecision.NOT_MATCHED
    return AdBlockDecision(
      matched = raw.getOrNull(0) == "1",
      important = raw.getOrNull(1) == "1",
      matchedFilter = raw.getOrNull(2),
      exceptionRule = raw.getOrNull(3),
      redirect = raw.getOrNull(4),
      rewrittenUrl = raw.getOrNull(5),
    )
  }

  internal fun getCosmeticResources(handle: Long, url: String): CosmeticResources {
    val raw = nativeGetCosmeticResources(handle, url) ?: return CosmeticResources.EMPTY
    val genericHide = raw.getOrNull(0) == "1"
    val hideSelectors = CosmeticSelectorSanitizer.decodeSelectorJsonArray(raw.getOrNull(1))
    val exceptions = CosmeticSelectorSanitizer.decodeExceptionJsonArray(raw.getOrNull(2))
    return CosmeticResources(
      hideSelectors = hideSelectors,
      exceptions = exceptions,
      genericHide = genericHide,
    )
  }

  internal fun getHiddenClassIdSelectors(
    handle: Long,
    classes: List<String>,
    ids: List<String>,
    exceptions: List<String>,
  ): List<String> {
    val cleanClasses = CosmeticSelectorSanitizer.sanitizeDomTokens(classes)
    val cleanIds = CosmeticSelectorSanitizer.sanitizeDomTokens(ids)
    if (cleanClasses.isEmpty() && cleanIds.isEmpty()) {
      return emptyList()
    }
    val rawJson =
      nativeGetHiddenClassIdSelectors(
        handle = handle,
        classes = cleanClasses.toTypedArray(),
        ids = cleanIds.toTypedArray(),
        exceptions = exceptions.toTypedArray(),
      )
    return CosmeticSelectorSanitizer.decodeSelectorJsonArray(rawJson)
  }

  internal fun destroyEngine(handle: Long) {
    if (handle != 0L) {
      nativeDestroyEngine(handle)
    }
  }

  @JvmStatic private external fun nativeCreateEngine(rules: String): Long

  @JvmStatic
  private external fun nativeCheckNetworkRequest(
    handle: Long,
    url: String,
    sourceUrl: String,
    requestType: String,
    method: String,
  ): Array<String?>?

  @JvmStatic
  private external fun nativeGetCosmeticResources(
    handle: Long,
    url: String,
  ): Array<String?>?

  @JvmStatic
  private external fun nativeGetHiddenClassIdSelectors(
    handle: Long,
    classes: Array<String>,
    ids: Array<String>,
    exceptions: Array<String>,
  ): String?

  @JvmStatic private external fun nativeDestroyEngine(handle: Long)
}

@VisibleForTesting
interface AdBlockEngineBackend : AutoCloseable {
  val isClosed: Boolean

  fun checkNetworkRequest(
    url: String,
    sourceUrl: String = "",
    requestType: String = "other",
    method: String = "GET",
  ): AdBlockDecision

  fun getCosmeticResources(url: String): CosmeticResources

  fun getHiddenClassIdSelectors(
    classes: List<String>,
    ids: List<String>,
    exceptions: List<String> = emptyList(),
  ): List<String>
}

/**
 * Thread-safe RAII wrapper over a native `adblock::Engine` pointer handle.
 */
class NativeAdBlockEngine internal constructor(initialHandle: Long) : AdBlockEngineBackend {
  private val handle = AtomicLong(initialHandle)
  private val lock = ReentrantReadWriteLock()

  override val isClosed: Boolean
    get() = handle.get() == 0L

  override fun checkNetworkRequest(
    url: String,
    sourceUrl: String,
    requestType: String,
    method: String,
  ): AdBlockDecision {
    return lock.read {
      val current = handle.get()
      check(current != 0L) { "NativeAdBlockEngine has already been destroyed." }
      AdBlockBridge.checkNetworkRequest(current, url, sourceUrl, requestType, method)
    }
  }

  override fun getCosmeticResources(url: String): CosmeticResources {
    return lock.read {
      val current = handle.get()
      check(current != 0L) { "NativeAdBlockEngine has already been destroyed." }
      AdBlockBridge.getCosmeticResources(current, url)
    }
  }

  override fun getHiddenClassIdSelectors(
    classes: List<String>,
    ids: List<String>,
    exceptions: List<String>,
  ): List<String> {
    return lock.read {
      val current = handle.get()
      check(current != 0L) { "NativeAdBlockEngine has already been destroyed." }
      AdBlockBridge.getHiddenClassIdSelectors(current, classes, ids, exceptions)
    }
  }

  override fun close() {
    lock.write {
      val current = handle.getAndSet(0L)
      if (current != 0L) {
        AdBlockBridge.destroyEngine(current)
      }
    }
  }
}
