package com.example.engine

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebStorage
import android.webkit.WebViewDatabase
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import com.example.data.DownloadEntity
import com.example.data.WebDataClearRequest
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

interface DataClearingBackend {
  suspend fun clearCookiesAndSiteAuth(context: Context)

  suspend fun clearSiteStorage(context: Context)

  suspend fun clearAppAndWebCache(context: Context)

  suspend fun clearDownloadedFiles(context: Context, downloads: List<DownloadEntity>)

  fun clearCookiesAndSiteStorageOnMainSync(context: Context, request: WebDataClearRequest) {}

  suspend fun clearSiteStorageFilesOnly(context: Context) {}
}

class AndroidDataClearingBackend(
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : DataClearingBackend {

  private fun isDeleteBrowsingDataSupported(): Boolean =
    try {
      WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
    } catch (_: Throwable) {
      false
    }

  @SuppressLint("RequiresFeature")
  override fun clearCookiesAndSiteStorageOnMainSync(
    context: Context,
    request: WebDataClearRequest,
  ) {
    if (request.clearCookiesAndSiteAuth) {
      val cookieManager = CookieManager.getInstance()
      cookieManager.removeAllCookies(null)
      cookieManager.flush()
      WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
      try {
        GeolocationPermissions.getInstance().clearAll()
      } catch (_: UnsupportedOperationException) {
        // Headless/Robolectric environments without an active Chromium WebView provider.
      }
    }
    if (request.clearSiteStorage) {
      val webStorage = WebStorage.getInstance()
      if (isDeleteBrowsingDataSupported()) {
        val mainHandler = Handler(Looper.getMainLooper())
        val mainExecutor = Executor { runnable ->
          if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
          } else {
            mainHandler.post(runnable)
          }
        }
        try {
          WebStorageCompat.deleteBrowsingData(webStorage, mainExecutor) {}
        } catch (_: Throwable) {
        }
      }
      webStorage.deleteAllData()
      @Suppress("DEPRECATION")
      WebViewDatabase.getInstance(context).clearFormData()
    }
  }

  override suspend fun clearSiteStorageFilesOnly(context: Context) {
    if (isDeleteBrowsingDataSupported()) {
      // Live Chromium providers clear site storage safely through WebStorageCompat.deleteBrowsingData
      // on the main thread; deleting open LevelDB/ServiceWorker directories on disk can crash WebView.
      return
    }
    withContext(ioDispatcher) {
      clearWebViewSiteStorageDirectories(context)
    }
  }

  override suspend fun clearCookiesAndSiteAuth(context: Context) {
    withContext(mainDispatcher) {
      val cookieManager = CookieManager.getInstance()
      withTimeoutOrNull(ASYNC_WEBVIEW_CALLBACK_TIMEOUT_MS) {
        suspendCancellableCoroutine { continuation ->
          cookieManager.removeAllCookies { _ ->
            if (continuation.isActive) {
              continuation.resume(Unit)
            }
          }
        }
      }
      cookieManager.flush()
      WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
      try {
        GeolocationPermissions.getInstance().clearAll()
      } catch (_: UnsupportedOperationException) {
        // Headless/Robolectric environments without an active Chromium WebView provider.
      }
    }
  }

  @SuppressLint("RequiresFeature")
  override suspend fun clearSiteStorage(context: Context) {
    val deleteBrowsingDataSupported = isDeleteBrowsingDataSupported()
    withContext(mainDispatcher) {
      val webStorage = WebStorage.getInstance()
      if (deleteBrowsingDataSupported) {
        val mainHandler = Handler(Looper.getMainLooper())
        val mainExecutor = Executor { runnable ->
          if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
          } else {
            mainHandler.post(runnable)
          }
        }
        withTimeoutOrNull(ASYNC_WEBVIEW_CALLBACK_TIMEOUT_MS) {
          suspendCancellableCoroutine { continuation ->
            WebStorageCompat.deleteBrowsingData(webStorage, mainExecutor) {
              if (continuation.isActive) {
                continuation.resume(Unit)
              }
            }
          }
        }
      }
      webStorage.deleteAllData()
      @Suppress("DEPRECATION")
      WebViewDatabase.getInstance(context).clearFormData()
    }
    if (!deleteBrowsingDataSupported) {
      withContext(ioDispatcher) {
        clearWebViewSiteStorageDirectories(context)
      }
    }
  }

  override suspend fun clearAppAndWebCache(context: Context) {
    withContext(ioDispatcher) {
      deleteCacheChildrenExcludingWebView(context.cacheDir)
      deleteCacheChildrenExcludingWebView(context.codeCacheDir)
    }
  }

  override suspend fun clearDownloadedFiles(context: Context, downloads: List<DownloadEntity>) {
    withContext(ioDispatcher) {
      val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
      val systemIds =
        downloads.asSequence().map { it.systemDownloadId }.filter { it > 0L }.distinct().toList()
      if (dm != null && systemIds.isNotEmpty()) {
        try {
          dm.remove(*systemIds.toLongArray())
        } catch (_: SecurityException) {
          // DownloadManager entries owned by other packages or unavailable in Robolectric fall back
          // to direct URI cleanup below.
        }
      }
      downloads.forEach { item ->
        val rawUri = item.localUri?.takeIf { it.isNotBlank() } ?: return@forEach
        val parsed = Uri.parse(rawUri)
        when (parsed.scheme?.lowercase()) {
          "file", null -> {
            val path = parsed.path ?: rawUri
            val target = File(path)
            if (target.exists() && !target.delete()) {
              throw IOException("Could not delete downloaded file: ${target.name}")
            }
          }
          "content" -> {
            context.contentResolver.delete(parsed, null, null)
          }
        }
      }
    }
  }

  private fun clearWebViewSiteStorageDirectories(context: Context) {
    val dataRoot =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        context.dataDir
      } else {
        context.filesDir.parentFile
      } ?: return
    val appWebViewRoot = File(dataRoot, "app_webview")
    if (!appWebViewRoot.exists()) return

    val profileRoots = listOf(File(appWebViewRoot, "Default"), appWebViewRoot)
    profileRoots.forEach { profileRoot ->
      if (!profileRoot.exists()) return@forEach
      SITE_STORAGE_DIR_NAMES.forEach { dirName ->
        val candidate = File(profileRoot, dirName)
        if (candidate.exists()) {
          if (!candidate.deleteRecursively()) {
            throw IOException("Failed to clear WebView storage directory: $dirName")
          }
        }
      }
    }
  }

  private fun deleteCacheChildrenExcludingWebView(cacheRoot: File?) {
    if (cacheRoot == null || !cacheRoot.exists()) return
    val children = cacheRoot.listFiles() ?: return
    children.forEach { child ->
      if (child.name in EXCLUDED_CACHE_DIR_NAMES) {
        return@forEach
      }
      if (!child.deleteRecursively()) {
        throw IOException("Failed to delete cache entry: ${child.name}")
      }
    }
  }

  companion object {
    private const val ASYNC_WEBVIEW_CALLBACK_TIMEOUT_MS = 2_000L

    // Preserving WebView/org.chromium.android_webview root cache directories matches Chromium &
    // DuckDuckGo Android behavior so WebView disk cache indexing is never broken on next load.
    internal val EXCLUDED_CACHE_DIR_NAMES =
      setOf("WebView", "org.chromium.android_webview")

    // Cookies and Cookies-journal are deliberately omitted here; cookie removal uses CookieManager.
    internal val SITE_STORAGE_DIR_NAMES =
      setOf(
        "Local Storage",
        "IndexedDB",
        "Session Storage",
        "Service Worker",
        "databases",
        "Cache Storage",
        "File System",
        "blob_storage",
        "Platform Notifications",
      )
  }
}
