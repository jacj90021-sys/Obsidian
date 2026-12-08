package com.example.ui

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.example.R

internal fun resolveDefaultBrowserSummary(context: Context): String {
  val probeIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
  val resolveInfo =
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.resolveActivity(
          probeIntent,
          PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
        )
      } else {
        @Suppress("DEPRECATION")
        context.packageManager.resolveActivity(probeIntent, PackageManager.MATCH_DEFAULT_ONLY)
      }
    } catch (_: Throwable) {
      null
    }
  val resolvedPkg = resolveInfo?.activityInfo?.packageName
  return when {
    resolvedPkg == context.packageName -> context.getString(R.string.setting_default_browser_obsidian)
    !resolvedPkg.isNullOrBlank() &&
      resolvedPkg != "android" &&
      !resolvedPkg.contains("resolver", ignoreCase = true) -> {
      val label = resolveInfo.loadLabel(context.packageManager)?.toString()?.trim()
      if (!label.isNullOrEmpty()) {
        context.getString(R.string.setting_default_browser_other, label)
      } else {
        context.getString(R.string.setting_default_browser_not_set)
      }
    }
    else -> context.getString(R.string.setting_default_browser_not_set)
  }
}

internal fun openDefaultBrowserSettings(
  context: Context,
  launchRoleIntent: (Intent) -> Unit,
  onUnavailable: () -> Unit,
) {
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
    val roleManager = context.getSystemService(RoleManager::class.java)
    if (
      roleManager != null &&
        roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER) &&
        !roleManager.isRoleHeld(RoleManager.ROLE_BROWSER)
    ) {
      try {
        launchRoleIntent(roleManager.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
        return
      } catch (_: Throwable) {
        // Fall through to system default apps settings.
      }
    }
  }
  val intent =
    Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  try {
    context.startActivity(intent)
  } catch (_: ActivityNotFoundException) {
    onUnavailable()
  }
}
