package com.example.engine.security

import androidx.annotation.VisibleForTesting
import java.util.UUID

/**
 * Transient metadata for a download started inside an active private session.
 * Never written to Room or SharedPreferences; wiped immediately when the private session ends.
 */
data class PrivateDownloadRecord(
  val systemDownloadId: Long,
  val mimeType: String,
  val contentLength: Long,
  val startedAtMs: Long = System.currentTimeMillis(),
)

data class PrivateTabCloseOutcome(
  val wasPrivate: Boolean,
  val sessionEndedProfileToDelete: String? = null,
)

/**
 * Tracks Obsidian's active ephemeral private browsing session.
 *
 * Isolation model:
 * - Multiple concurrent private tabs in the same private session share a single ephemeral WebKit
 *   `Profile` (`obsidian_private_s_<id>`) so login state, session cookies, and storage work across
 *   private tabs while staying completely partitioned from the normal (`Default`) profile.
 * - Intermediate private tab closures destroy only that tab's WebView and tab-local handlers;
 *   only closing the **final** private tab (or triggering Burn / browser teardown) terminates the
 *   session profile and clears its transient metadata.
 * - Startup / crash orphan cleanup sweeps all `obsidian_private_*` profiles not present in
 *   [activeProfileNames] without touching normal browsing data.
 */
@VisibleForTesting
class PrivateSessionCoordinator {
  private val lock = Any()
  private var activeSessionProfileName: String? = null
  private val registeredPrivateTabs = LinkedHashSet<String>()
  private val transientDownloads = mutableListOf<PrivateDownloadRecord>()

  fun registerPrivateTab(tabId: String): String {
    synchronized(lock) {
      val existingSession = activeSessionProfileName
      val sessionProfile =
        if (existingSession != null) {
          existingSession
        } else {
          newSessionProfileName().also { activeSessionProfileName = it }
        }
      registeredPrivateTabs.add(tabId)
      return sessionProfile
    }
  }

  fun hasPrivateTab(tabId: String): Boolean {
    synchronized(lock) {
      return tabId in registeredPrivateTabs
    }
  }

  fun getProfileNameForTab(tabId: String): String? {
    synchronized(lock) {
      return if (tabId in registeredPrivateTabs) activeSessionProfileName else null
    }
  }

  fun getActiveSessionProfileName(): String? {
    synchronized(lock) {
      return activeSessionProfileName
    }
  }

  fun activeProfileNames(): Set<String> {
    synchronized(lock) {
      return activeSessionProfileName?.let { setOf(it) } ?: emptySet()
    }
  }

  fun activePrivateTabCount(): Int {
    synchronized(lock) {
      return registeredPrivateTabs.size
    }
  }

  fun closePrivateTab(tabId: String): PrivateTabCloseOutcome {
    synchronized(lock) {
      val wasPrivate = registeredPrivateTabs.remove(tabId)
      if (!wasPrivate) {
        return PrivateTabCloseOutcome(wasPrivate = false, sessionEndedProfileToDelete = null)
      }
      if (registeredPrivateTabs.isEmpty()) {
        val endedProfile = activeSessionProfileName
        activeSessionProfileName = null
        transientDownloads.clear()
        return PrivateTabCloseOutcome(wasPrivate = true, sessionEndedProfileToDelete = endedProfile)
      }
      return PrivateTabCloseOutcome(wasPrivate = true, sessionEndedProfileToDelete = null)
    }
  }

  fun endSessionAll(): String? {
    synchronized(lock) {
      registeredPrivateTabs.clear()
      transientDownloads.clear()
      val endedProfile = activeSessionProfileName
      activeSessionProfileName = null
      return endedProfile
    }
  }

  fun recordTransientDownload(record: PrivateDownloadRecord) {
    synchronized(lock) {
      if (activeSessionProfileName == null) return
      transientDownloads.add(record)
    }
  }

  fun getTransientDownloadsSnapshot(): List<PrivateDownloadRecord> {
    synchronized(lock) {
      return transientDownloads.toList()
    }
  }

  fun findOrphanedPrivateProfileNames(allProfileNames: Collection<String>): List<String> {
    synchronized(lock) {
      val active = activeProfileNames()
      return allProfileNames.filter { name ->
        isObsidianPrivateProfileName(name) && name !in active
      }
    }
  }

  companion object {
    const val PRIVATE_PROFILE_PREFIX = "obsidian_private_"
    const val PRIVATE_SESSION_PREFIX = "obsidian_private_s_"

    fun isObsidianPrivateProfileName(name: String?): Boolean {
      return !name.isNullOrBlank() && name.startsWith(PRIVATE_PROFILE_PREFIX)
    }

    private fun newSessionProfileName(): String {
      val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
      return "$PRIVATE_SESSION_PREFIX$suffix"
    }
  }
}
