package com.example

import com.example.data.BrowserDao
import com.example.data.BookmarkEntity
import com.example.data.DownloadEntity
import com.example.data.FilterListEntity
import com.example.data.HistoryEntity
import com.example.data.SavedTabEntity
import com.example.data.ShortcutEntity
import com.example.data.SiteProtectionPolicyEntity
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockPolicy
import com.example.engine.adblock.AdBlockPolicySnapshot
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.EngineLoadOutcome
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.FilterListFetchResult
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListTransport
import com.example.engine.adblock.ProtectionDisableReason
import com.example.engine.adblock.SyncOutcome
import com.example.engine.adblock.WebViewRequestInterceptor
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Host JVM + native `libobsidian_adblock.so` tests for P7 policy normalization, subdomain
 * dot-boundary resolution, native runtime global/per-site bypass & restore, and stored list
 * toggling without network re-download.
 */
class AdBlockPolicyAndEngineTest {

  private fun loadHostNativeLibraryIfPresent(): Boolean {
    val candidates =
      listOf(
        File("native/obsidian-adblock/target/release/libobsidian_adblock.so"),
        File("../native/obsidian-adblock/target/release/libobsidian_adblock.so"),
      )
    val hostLib = candidates.firstOrNull { it.isFile } ?: return false
    AdBlockBridge.loadFromPathForTest(hostLib.canonicalPath)
    return true
  }

  private class InMemoryBrowserDao : BrowserDao {
    private val filterListsFlow = MutableStateFlow<List<FilterListEntity>>(emptyList())
    private val sitePoliciesFlow = MutableStateFlow<List<SiteProtectionPolicyEntity>>(emptyList())

    override fun observeShortcuts(): Flow<List<ShortcutEntity>> = MutableStateFlow(emptyList())
    override suspend fun countShortcuts(): Int = 0
    override suspend fun maxShortcutOrder(): Int = -1
    override suspend fun insertShortcuts(items: List<ShortcutEntity>) = Unit
    override suspend fun insertShortcut(item: ShortcutEntity) = Unit
    override suspend fun deleteShortcutById(id: Long) = Unit

    override fun observeBookmarks(): Flow<List<BookmarkEntity>> = MutableStateFlow(emptyList())
    override suspend fun findBookmarkByUrl(url: String): BookmarkEntity? = null
    override suspend fun insertBookmark(bookmark: BookmarkEntity) = Unit
    override suspend fun deleteBookmarkById(id: Long) = Unit
    override suspend fun deleteBookmarkByUrl(url: String) = Unit

    override fun observeHistory(): Flow<List<HistoryEntity>> = MutableStateFlow(emptyList())
    override suspend fun insertHistory(entry: HistoryEntity) = Unit
    override suspend fun deleteHistoryById(id: Long) = Unit
    override suspend fun clearHistory() = Unit

    override fun observeDownloads(): Flow<List<DownloadEntity>> = MutableStateFlow(emptyList())
    override suspend fun insertDownload(download: DownloadEntity): Long = 0L
    override suspend fun updateDownloadStatus(
      systemDownloadId: Long,
      status: String,
      totalBytes: Long,
      localUri: String?,
    ) = Unit
    override suspend fun deleteDownloadById(id: Long) = Unit
    override suspend fun clearDownloads() = Unit

    override suspend fun getSavedTabs(): List<SavedTabEntity> = emptyList()
    override suspend fun upsertTab(tab: SavedTabEntity) = Unit
    override suspend fun upsertTabs(tabs: List<SavedTabEntity>) = Unit
    override suspend fun deleteTabById(id: String) = Unit
    override suspend fun clearTabs() = Unit

    override fun observeFilterLists(): Flow<List<FilterListEntity>> =
      filterListsFlow.map { list -> list.sortedWith(compareBy({ it.sortOrder }, { it.displayName })) }

    override suspend fun getFilterLists(): List<FilterListEntity> =
      filterListsFlow.value.sortedWith(compareBy({ it.sortOrder }, { it.displayName }))

    override suspend fun getFilterListById(id: String): FilterListEntity? =
      filterListsFlow.value.firstOrNull { it.id == id }

    override suspend fun insertFilterListsIfMissing(lists: List<FilterListEntity>) {
      val current = filterListsFlow.value.associateBy { it.id }.toMutableMap()
      lists.forEach { item -> current.putIfAbsent(item.id, item) }
      filterListsFlow.value = current.values.toList()
    }

    override suspend fun upsertFilterList(list: FilterListEntity) {
      val current = filterListsFlow.value.associateBy { it.id }.toMutableMap()
      current[list.id] = list
      filterListsFlow.value = current.values.toList()
    }

    override suspend fun updateFilterListEnabled(id: String, enabled: Boolean) {
      val existing = getFilterListById(id) ?: return
      upsertFilterList(existing.copy(enabled = enabled))
    }

    override fun observeSiteProtectionPolicies(): Flow<List<SiteProtectionPolicyEntity>> =
      sitePoliciesFlow.map { list -> list.sortedBy { it.hostname } }

    override suspend fun getSiteProtectionPolicies(): List<SiteProtectionPolicyEntity> =
      sitePoliciesFlow.value.sortedBy { it.hostname }

    override suspend fun getSiteProtectionPolicy(hostname: String): SiteProtectionPolicyEntity? =
      sitePoliciesFlow.value.firstOrNull { it.hostname == hostname }

    override suspend fun upsertSiteProtectionPolicy(policy: SiteProtectionPolicyEntity) {
      val current = sitePoliciesFlow.value.associateBy { it.hostname }.toMutableMap()
      current[policy.hostname] = policy
      sitePoliciesFlow.value = current.values.toList()
    }

    override suspend fun deleteSiteProtectionPolicy(hostname: String) {
      sitePoliciesFlow.value = sitePoliciesFlow.value.filterNot { it.hostname == hostname }
    }

    override suspend fun clearSiteProtectionPolicies() {
      sitePoliciesFlow.value = emptyList()
    }
  }

  private class CountingTransport(
    private val handler: suspend (url: String) -> FilterListFetchResult,
  ) : FilterListTransport {
    var callCount: Int = 0

    override suspend fun fetch(
      sourceUrl: String,
      ifNoneMatch: String?,
      ifModifiedSince: String?,
      maxBytes: Long,
    ): FilterListFetchResult {
      callCount += 1
      return handler(sourceUrl)
    }
  }

  @Test
  fun `hostname normalization strips path query port userinfo and rejects invalid or wildcard inputs`() {
    assertEquals("example.com", AdBlockPolicy.normalizeTargetHost("https://user:pass@Example.COM:8443/a/b?x=1#top"))
    assertEquals("m.example.co.uk", AdBlockPolicy.normalizeTargetHost("http://m.example.co.uk/news"))
    assertEquals("news.ycombinator.com", AdBlockPolicy.normalizeTargetHost("  News.YCombinator.com. "))
    assertEquals("xn--mnchen-3ya.de", AdBlockPolicy.normalizeTargetHost("https://münchen.de/fahrplan"))
    assertEquals("192.168.1.50", AdBlockPolicy.normalizeTargetHost("http://192.168.1.50:8080/admin"))
    assertEquals("2001:db8:0:0:0:0:0:1", AdBlockPolicy.normalizeTargetHost("http://[2001:0db8::1]:9000/status"))
    assertEquals("localhost", AdBlockPolicy.normalizeTargetHost("http://localhost:3000/test"))

    // Rejected inputs
    assertNull(AdBlockPolicy.normalizeTargetHost(null))
    assertNull(AdBlockPolicy.normalizeTargetHost("   "))
    assertNull(AdBlockPolicy.normalizeTargetHost("*.example.com"))
    assertNull(AdBlockPolicy.normalizeTargetHost("example.*"))
    assertNull(AdBlockPolicy.normalizeTargetHost("ftp://example.com/file"))
    assertNull(AdBlockPolicy.normalizeTargetHost("javascript:alert(1)"))
    assertNull(AdBlockPolicy.normalizeTargetHost("about:blank"))
    assertNull(AdBlockPolicy.normalizeTargetHost("file:///etc/hosts"))
    assertNull(AdBlockPolicy.normalizeTargetHost("data:text/html,<h1>hi</h1>"))
    assertNull(AdBlockPolicy.normalizeTargetHost("com"))
    assertNull(AdBlockPolicy.normalizeTargetHost("co.uk"))
    assertNull(AdBlockPolicy.normalizeTargetHost("example.com/path/without/scheme"))
    assertNull(AdBlockPolicy.normalizeTargetHost("not a valid host"))
  }

  @Test
  fun `per-site policy follows strict dot-boundary subdomain model and global override`() {
    val snapshot =
      AdBlockPolicySnapshot(
        globalEnabled = true,
        sitePolicies =
          mapOf(
            "example.com" to false,
            "trusted.example.com" to true,
            "app.other.org" to false,
          ),
      )

    // Matches exact host & subdomains via dot boundary
    val root = AdBlockPolicy.resolveProtection("https://example.com/news", snapshot)
    assertFalse(root.effectiveEnabled)
    assertEquals(ProtectionDisableReason.SITE_EXCEPTION, root.reason)
    assertEquals("example.com", root.matchedPolicyHost)

    val sub = AdBlockPolicy.resolveProtection("https://a.b.example.com/article", snapshot)
    assertFalse(sub.effectiveEnabled)
    assertEquals("example.com", sub.matchedPolicyHost)

    // Most-specific child policy wins if explicitly present
    val trustedSub = AdBlockPolicy.resolveProtection("https://trusted.example.com/home", snapshot)
    assertTrue(trustedSub.effectiveEnabled)
    assertEquals("trusted.example.com", trustedSub.matchedPolicyHost)

    // Sibling / lookalike host NEVER accidentally matches
    val lookalike = AdBlockPolicy.resolveProtection("https://badexample.com/", snapshot)
    assertTrue(lookalike.effectiveEnabled)
    assertNull(lookalike.matchedPolicyHost)

    val suffixAttack = AdBlockPolicy.resolveProtection("https://example.com.attacker.org/", snapshot)
    assertTrue(suffixAttack.effectiveEnabled)

    // Narrower rule app.other.org does not affect other.org
    assertTrue(AdBlockPolicy.resolveProtection("https://other.org/", snapshot).effectiveEnabled)
    assertFalse(AdBlockPolicy.resolveProtection("https://v2.app.other.org/", snapshot).effectiveEnabled)

    // Global disable overrides everything
    val globallyDisabled = snapshot.copy(globalEnabled = false)
    val forcedOff = AdBlockPolicy.resolveProtection("https://unrelated.org/", globallyDisabled)
    assertFalse(forcedOff.effectiveEnabled)
    assertEquals(ProtectionDisableReason.GLOBAL_DISABLED, forcedOff.reason)
  }

  @Test
  fun `native runtime enforces global pause restore and per-site exceptions for both network and cosmetic rules`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      val rules =
        """
        ||doubleclick.net^${'$'}third-party
        ||tracker.example.com/pixel.js
        example.com##.promo-banner
        ##.global-ad-slot
        """.trimIndent()
      assertTrue(runtime.initialize(rules, EngineRuleSource.DOWNLOADED_LISTS, listOf("easylist")))

      // 1. Baseline: network and cosmetic active
      val adReqBefore =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://ads.doubleclick.net/banner.js",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
          topLevelPageUrl = "https://www.example.com/news",
        )
      assertNotNull(adReqBefore)
      assertTrue(adReqBefore!!.decision.matched)
      val cosmeticBefore = runtime.getCosmeticResources("https://www.example.com/news")
      assertTrue(cosmeticBefore.hideSelectors.contains(".promo-banner"))
      assertTrue(runtime.getHiddenClassIdSelectors(listOf("global-ad-slot"), emptyList(), emptyList()).contains(".global-ad-slot"))

      // 2. Global disable stops both network AND cosmetic filtering immediately
      runtime.setGlobalEnabled(false)
      val adReqPaused =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://ads.doubleclick.net/banner.js",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
          topLevelPageUrl = "https://www.example.com/news",
        )
      assertNull(adReqPaused)
      assertFalse(runtime.checkNetworkRequest("https://ads.doubleclick.net/banner.js", "https://www.example.com/news", "script").matched)
      assertTrue(runtime.getCosmeticResources("https://www.example.com/news").hideSelectors.isEmpty())
      assertTrue(runtime.getHiddenClassIdSelectors(listOf("global-ad-slot"), emptyList(), emptyList()).isEmpty())

      // 3. Re-enable globally restores both network and cosmetic without re-initializing engine
      runtime.setGlobalEnabled(true)
      assertTrue(runtime.checkNetworkRequest("https://ads.doubleclick.net/banner.js", "https://www.example.com/news", "script").matched)
      assertTrue(runtime.getCosmeticResources("https://www.example.com/news").hideSelectors.contains(".promo-banner"))

      // 4. Per-site exception for example.com pauses protection on m.example.com and example.com, not other sites
      runtime.setSitePolicies(mapOf("example.com" to false))
      assertNull(
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://ads.doubleclick.net/banner.js",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
          topLevelPageUrl = "https://m.example.com/news",
        )
      )
      assertFalse(runtime.checkNetworkRequest("https://tracker.example.com/pixel.js", "https://example.com/", "script").matched)
      assertTrue(runtime.getCosmeticResources("https://m.example.com/news").hideSelectors.isEmpty())

      // Sibling lookalike and unrelated sites remain protected
      assertTrue(runtime.checkNetworkRequest("https://ads.doubleclick.net/banner.js", "https://badexample.com/", "script").matched)
      assertTrue(runtime.checkNetworkRequest("https://ads.doubleclick.net/banner.js", "https://news.other.org/", "script").matched)

      // 5. Removing per-site exception restores network and cosmetic protection
      runtime.setSitePolicies(emptyMap())
      assertTrue(runtime.checkNetworkRequest("https://ads.doubleclick.net/banner.js", "https://m.example.com/news", "script").matched)
      assertTrue(runtime.getCosmeticResources("https://m.example.com/news").hideSelectors.contains(".promo-banner"))
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `filter list enable disable toggles rebuild native engine from local cache without redownloading`() =
    runTest {
      assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

      val storageDir = Files.createTempDirectory("obsidian_p7_list_toggle").toFile()
      val dao = InMemoryBrowserDao()
      val runtime = AdBlockRuntime()
      val transport = CountingTransport { url ->
        val payload =
          if (url.contains("easyprivacy")) {
            "! Title: EasyPrivacy\n||analytics.example.net^${'$'}third-party\n"
          } else {
            "! Title: EasyList\n||ads.example.com^${'$'}third-party\n"
          }
        FilterListFetchResult.Downloaded(payload.toByteArray(StandardCharsets.UTF_8), "\"v1\"", null)
      }

      try {
        val manager =
          FilterListManager(
            dao = dao,
            storage = FilterListStorage(storageDir),
            adBlockRuntime = runtime,
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            minRefreshIntervalMs = 0L,
          )

        val sync = manager.syncEnabledLists(force = true) as SyncOutcome.Completed
        assertTrue(sync.loadedFromDownloadedLists)
        assertEquals(2, transport.callCount)
        assertTrue(runtime.checkNetworkRequest("https://ads.example.com/ad.js", "https://news.org/", "script").matched)
        assertTrue(runtime.checkNetworkRequest("https://analytics.example.net/t.js", "https://news.org/", "script").matched)

        // Disable EasyPrivacy -> tracker rule stops blocking while ad rule continues; 0 network fetches!
        val afterDisablePrivacy = manager.setListEnabled(DefaultFilterLists.EASYPRIVACY_ID, false)
        assertEquals(EngineLoadOutcome.LOADED_DOWNLOADED_LISTS, afterDisablePrivacy)
        assertEquals(2, transport.callCount)
        assertTrue(runtime.checkNetworkRequest("https://ads.example.com/ad.js", "https://news.org/", "script").matched)
        assertFalse(runtime.checkNetworkRequest("https://analytics.example.net/t.js", "https://news.org/", "script").matched)

        // Disable EasyList too -> all disabled -> engine shuts down cleanly
        val afterDisableAll = manager.setListEnabled(DefaultFilterLists.EASYLIST_ID, false)
        assertEquals(EngineLoadOutcome.DISABLED_ALL, afterDisableAll)
        assertFalse(runtime.isInitialized)

        // Re-enable EasyPrivacy from valid stored copy -> NO download, immediately blocks analytics
        val afterReEnable = manager.setListEnabled(DefaultFilterLists.EASYPRIVACY_ID, true)
        assertEquals(EngineLoadOutcome.LOADED_DOWNLOADED_LISTS, afterReEnable)
        assertEquals(2, transport.callCount)
        assertTrue(runtime.checkNetworkRequest("https://analytics.example.net/t.js", "https://news.org/", "script").matched)
        assertFalse(runtime.checkNetworkRequest("https://ads.example.com/ad.js", "https://news.org/", "script").matched)
      } finally {
        runtime.shutdown()
        storageDir.deleteRecursively()
      }
    }

  @Test
  fun `concurrent policy updates and engine reinitializations never crash or fail reader threads`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    val stop = AtomicBoolean(false)
    val pool = Executors.newFixedThreadPool(4)
    val startLatch = CountDownLatch(1)

    try {
      assertTrue(runtime.initialize("||ads.example.com^\nexample.com##.ad"))
      val readers =
        (0 until 4).map {
          pool.submit(
            Callable {
              startLatch.await(5, TimeUnit.SECONDS)
              var iterations = 0
              while (!stop.get() || iterations < 40) {
                runtime.checkNetworkRequest("https://ads.example.com/a.js", "https://site.org/", "script")
                runtime.getCosmeticResources("https://example.com/")
                runtime.getHiddenClassIdSelectors(listOf("ad"), emptyList(), emptyList())
                iterations += 1
              }
              iterations
            }
          )
        }

      startLatch.countDown()
      repeat(10) { idx ->
        runtime.setGlobalEnabled(idx % 2 == 0)
        runtime.setSitePolicies(if (idx % 3 == 0) mapOf("example.com" to false) else emptyMap())
        runtime.reinitialize("||ads.example.com^\nexample.com##.ad-$idx")
      }
      stop.set(true)

      assertTrue(readers.sumOf { it.get(10, TimeUnit.SECONDS) } >= 160)
    } finally {
      stop.set(true)
      pool.shutdownNow()
      runtime.shutdown()
    }
  }
}
