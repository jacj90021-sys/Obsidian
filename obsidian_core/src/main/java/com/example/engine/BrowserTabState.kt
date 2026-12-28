package com.example.engine

import java.util.UUID

data class BrowserTabState(
  val id: String = UUID.randomUUID().toString(),
  val title: String = "Home",
  val url: String? = null,
  val isLoading: Boolean = false,
  val progress: Int = 0,
  val canGoBack: Boolean = false,
  val canGoForward: Boolean = false,
  val desktopMode: Boolean = false,
  val isPrivate: Boolean = false,
  val errorMessage: String? = null,
  val webViewGeneration: Int = 0,
  val rendererCrashCount: Int = 0,
  val pageZoomPercent: Int = PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT,
) {
  val isHomePage: Boolean
    get() = url.isNullOrBlank()
}
