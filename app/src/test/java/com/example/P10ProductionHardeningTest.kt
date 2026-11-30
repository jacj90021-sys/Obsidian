package com.example

import com.example.data.BookmarkEntity
import com.example.data.BrowserDao
import com.example.data.DownloadEntity
import com.example.data.FilterListEntity
import com.example.data.HistoryEntity
import com.example.data.SavedTabEntity
import com.example.data.ShortcutEntity
import com.example.data.SiteProtectionPolicyEntity
import com.example.engine.adblock.AdBlockPolicy
import com.example.engine.adblock.AdBlockPolicySnapshot
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.FilterListFetchResult
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListTransport
import com.example.engine.adblock.FilterListValidationResult
import com.example.engine.adblock.FilterListValidator
import com.example.engine.adblock.ListSyncStatus
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.RequestClassifier
import com.example.engine.adblock.ScriptletRuleIndex
import com.example.engine.adblock.SyncOutcome
import com.example.engine.adblock.WebViewRequestInterceptor
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.measureNanoTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P10 Production Hardening verification across filtering policy accuracy, PSL/IDN/header edge
 * cases, scriptlet/compatibility fixtures, failure recovery, and repeatable JVM benchmarks.
 */
class P10ProductionHardeningTest {

  private class InMemoryDao : BrowserDao {
    private val filterLists = MutableStateFlow<List<FilterListEntity>>(emptyList())
    private val policies = MutableStateFlow<List<SiteProtectionPolicyEntity>>(emptyList())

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
      filterLists.map { list -> list.sortedWith(compareBy({ it.sortOrder }, { it.id })) }

    override suspend fun getFilterLists(): List<FilterListEntity> =
      filterLists.value.sortedWith(compareBy({ it.sortOrder }, { it.id }))

    override suspend fun getFilterListById(id: String): FilterListEntity? =
      filterLists.value.firstOrNull { it.id == id }

    override suspend fun insertFilterListsIfMissing(lists: List<FilterListEntity>) {
      val map = filterLists.value.associateBy { it.id }.toMutableMap()
      lists.forEach { map.putIfAbsent(it.id, it) }
      filterLists.value = map.values.toList()
    }

    override suspend fun upsertFilterList(list: FilterListEntity) {
      val map = filterLists.value.associateBy { it.id }.toMutableMap()
      map[list.id] = list
      filterLists.value = map.values.toList()
    }

    override suspend fun updateFilterListEnabled(id: String, enabled: Boolean) {
      val existing = getFilterListById(id) ?: return
      upsertFilterList(existing.copy(enabled = enabled))
    }

    override fun observeSiteProtectionPolicies(): Flow<List<SiteProtectionPolicyEntity>> =
      policies.map { list -> list.sortedBy { it.hostname } }

    override suspend fun getSiteProtectionPolicies(): List<SiteProtectionPolicyEntity> =
      policies.value.sortedBy { it.hostname }

    override suspend fun getSiteProtectionPolicy(hostname: String): SiteProtectionPolicyEntity? =
      policies.value.firstOrNull { it.hostname == hostname }

    override suspend fun upsertSiteProtectionPolicy(policy: SiteProtectionPolicyEntity) {
      val map = policies.value.associateBy { it.hostname }.toMutableMap()
      map[policy.hostname] = policy
      policies.value = map.values.toList()
    }

    override suspend fun deleteSiteProtectionPolicy(hostname: String) {
      policies.value = policies.value.filterNot { it.hostname == hostname }
    }

    override suspend fun clearSiteProtectionPolicies() {
      policies.value = emptyList()
    }
  }

  @Test
  fun `multi-category website compatibility fixtures classify first-party third-party and origin locks cleanly`() {
    data class SiteFixture(
      val category: String,
      val topUrl: String,
      val expectedOrigin: String,
      val firstPartyResource: String,
      val thirdPartyAdResource: String,
    )

    val fixtures =
      listOf(
        SiteFixture("Search", "https://www.google.com/search?q=obsidian", "https://www.google.com", "https://apis.google.com/js/api.js", "https://doubleclick.net/pixel.js"),
        SiteFixture("News", "https://edition.news.co.uk/world/story", "https://edition.news.co.uk", "https://static.news.co.uk/app.js", "https://ads.adnetwork.example/banner.js"),
        SiteFixture("Video", "https://video.example.com/watch?v=1", "https://video.example.com", "https://cdn.example.com/player.mp4", "https://metrics.tracker.example/ping"),
        SiteFixture("Social", "https://social.example.org/feed", "https://social.example.org", "https://media.example.org/avatar.png", "https://beacon.analytics.example/hit"),
        SiteFixture("E-commerce", "https://shop.example.net/checkout", "https://shop.example.net", "https://pay.example.net/sdk.js", "https://retargeting.example/pixel.gif"),
        SiteFixture("Forum", "https://forum.example.org/t/123", "https://forum.example.org", "https://forum.example.org/assets/app.css", "https://adserver.example/ad.js"),
        SiteFixture("Docs", "https://kotlin.github.io/docs/home", "https://kotlin.github.io", "https://kotlin.github.io/docs/main.css", "https://other.github.io/track.js"),
        SiteFixture("WebApp", "https://app.localhost:8080/workspace", "https://app.localhost:8080", "https://app.localhost:8080/bundle.js", "https://tracker.external.test/collect"),
        SiteFixture("SPA", "https://spa.example.com/#/dashboard", "https://spa.example.com", "https://api.example.com/v2/me", "https://telemetry.example.org/e.js"),
        SiteFixture("ServiceWorker", "https://pwa.example.com/sw-scope/", "https://pwa.example.com", "https://pwa.example.com/chunk-42.js", "https://ads.thirdparty.test/sw-ad.js"),
      )

    for (fixture in fixtures) {
      assertEquals(
        "Origin rule mismatch for ${fixture.category}",
        fixture.expectedOrigin,
        CosmeticScriptBuilder.extractAllowedOriginRule(fixture.topUrl),
      )
      assertEquals(
        "Expected 1P for ${fixture.category}",
        PartyRelationship.FIRST_PARTY,
        RequestClassifier.classifyParty(fixture.firstPartyResource, fixture.topUrl),
      )
      assertEquals(
        "Expected 3P for ${fixture.category}",
        PartyRelationship.THIRD_PARTY,
        RequestClassifier.classifyParty(fixture.thirdPartyAdResource, fixture.topUrl),
      )
    }

    // Multi-tenant hosting PSL isolation check: userA.github.io vs userB.github.io must be 3P!
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty("https://attacker.github.io/track.js", "https://docs.github.io/"),
    )
    // Wildcard + exception PSL edge cases
    assertEquals("city.kawasaki.jp", RequestClassifier.extractRegistrableDomain("www.city.kawasaki.jp"))
    assertEquals("sub.user.bd", RequestClassifier.extractRegistrableDomain("a.sub.user.bd"))
    // IPv6 canonical compression equality
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty("http://[2001:db8::1]/a.js", "http://[2001:0db8:0000:0000:0000:0000:0000:0001]:8443/"),
    )
    // Case-insensitive HTTP header extraction
    assertEquals(
      "https://page.example.com/",
      WebViewRequestInterceptor.resolveSourceUrl(
        topLevelPageUrl = null,
        headers = mapOf("rEfErEr" to "https://page.example.com/"),
      ),
    )
    // Bypass main-frame and non-HTTP schemes cleanly
    val uninitRuntime = AdBlockRuntime()
    assertNull(
      WebViewRequestInterceptor.evaluateRequest(
        adBlockRuntime = uninitRuntime,
        requestUrl = "https://ads.example.com/ad.js",
        isForMainFrame = true,
      )
    )
    assertNull(
      WebViewRequestInterceptor.evaluateRequest(
        adBlockRuntime = uninitRuntime,
        requestUrl = "javascript:alert(1)",
        isForMainFrame = false,
      )
    )
  }

  @Test
  fun `validator rejects binary DCL executables, HTML error pages, NUL bytes, and preserves last-known-good storage`() =
    runTest {
      // Binary & HTML payloads MUST fail validation strictly (No-DCL + integrity guard)
      val invalidPayloads =
        listOf(
          "empty" to ByteArray(0),
          "html" to "<!DOCTYPE html><html><body>502 Bad Gateway</body></html>".toByteArray(),
          "json" to """{"error":"rate_limited"}""".toByteArray(),
          "elf" to byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1),
          "dex" to byteArrayOf('d'.code.toByte(), 'e'.code.toByte(), 'x'.code.toByte(), '\n'.code.toByte(), 0),
          "zip" to byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0),
          "nul_byte" to "||ads.example.com^\u0000malicious".toByteArray(),
          "comments_only" to "! Title: Empty\n! Just comments\n".toByteArray(),
        )
      for ((label, bytes) in invalidPayloads) {
        val result = FilterListValidator.validate(bytes)
        assertTrue("Expected Invalid for $label", result is FilterListValidationResult.Invalid)
      }

      // Good stored list must survive corrupted sync, server errors, and coroutine cancellation cleanly
      val dir = Files.createTempDirectory("obsidian_p10_recovery").toFile()
      val dao = InMemoryDao()
      val runtime = AdBlockRuntime()
      var mode = "good"
      val cancelEntered = CountDownLatch(1)
      val releaseCancel = CountDownLatch(1)

      val transport =
        object : FilterListTransport {
          override suspend fun fetch(
            sourceUrl: String,
            ifNoneMatch: String?,
            ifModifiedSince: String?,
            maxBytes: Long,
          ): FilterListFetchResult {
            return when (mode) {
              "good" ->
                FilterListFetchResult.Downloaded(
                  bytes = "! Title: EasyList\n||ads.example.com^\n".toByteArray(StandardCharsets.UTF_8),
                  etag = "\"v1\"",
                  lastModified = null,
                )
              "corrupt_html" ->
                FilterListFetchResult.Downloaded(
                  bytes = "<html>503 Unavailable</html>".toByteArray(StandardCharsets.UTF_8),
                  etag = "\"v2\"",
                  lastModified = null,
                )
              "cancel" -> {
                cancelEntered.countDown()
                releaseCancel.await(5, TimeUnit.SECONDS)
                throw CancellationException("Simulated worker cancellation")
              }
              else -> FilterListFetchResult.Failed("Network timeout", retryable = true)
            }
          }
        }

      try {
        val storage = FilterListStorage(dir)
        val manager =
          FilterListManager(
            dao = dao,
            storage = storage,
            adBlockRuntime = runtime,
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            minRefreshIntervalMs = 0L,
          )

        val initial = manager.syncEnabledLists(force = true) as SyncOutcome.Completed
        assertTrue(initial.results.all { it.status == ListSyncStatus.UPDATED })
        val baselineValid = storage.readValidated(DefaultFilterLists.EASYLIST_ID)
        assertNotNull(baselineValid)

        // Attempt 2: corrupt HTML response -> fails cleanly AND retains last-known-good file
        mode = "corrupt_html"
        val corruptSync = manager.syncEnabledLists(force = true) as SyncOutcome.Completed
        assertTrue(corruptSync.allFailed)
        assertFalse(corruptSync.hasRetryableFailure)
        val retainedAfterCorrupt = storage.readValidated(DefaultFilterLists.EASYLIST_ID)
        assertEquals(baselineValid!!.contentHash, retainedAfterCorrupt!!.contentHash)

        // Attempt 3: mid-sync cancellation -> restores DAO state out of STATUS_DOWNLOADING & keeps file
        mode = "cancel"
        val syncJob = async(Dispatchers.IO) { manager.syncEnabledLists(force = true) }
        assertTrue(cancelEntered.await(3, TimeUnit.SECONDS))
        syncJob.cancel()
        releaseCancel.countDown()
        runCatching { syncJob.await() }

        val afterCancel = dao.getFilterListById(DefaultFilterLists.EASYLIST_ID)!!
        assertEquals(FilterListEntity.STATUS_READY, afterCancel.downloadStatus)
        assertNotNull(storage.readValidated(DefaultFilterLists.EASYLIST_ID))
      } finally {
        runtime.shutdown()
        dir.deleteRecursively()
      }
    }

  @Test
  fun `repeatable P10 JVM benchmarks and optional tmp EasyList EasyPrivacy audit run within latency budgets`() {
    // Benchmark 1: FilterListValidator SHA-256 + parsing on real /tmp lists if available, else 2 MiB synthetic list
    val easyListFile = File("/tmp/easylist.txt")
    val easyPrivacyFile = File("/tmp/easyprivacy.txt")
    val hasRealLists = easyListFile.isFile && easyPrivacyFile.isFile

    val payloadBytes =
      if (hasRealLists) {
        easyListFile.readBytes()
      } else {
        buildString(2_000_000) {
          append("! Title: Synthetic Benchmark List\n")
          repeat(45_000) { idx ->
            append("||ad-slot-").append(idx).append(".example.com^\$third-party\n")
          }
          append("example.com##+js(set-constant, adEnabled, false)\n")
        }.toByteArray(StandardCharsets.UTF_8)
      }

    var validated: FilterListValidationResult? = null
    val validateMs =
      measureNanoTime {
        validated = FilterListValidator.validate(payloadBytes)
      } / 1_000_000.0
    assertTrue(validated is FilterListValidationResult.Valid)

    val shaMs =
      measureNanoTime {
        repeat(5) { FilterListValidator.sha256Hex(payloadBytes) }
      } / 5_000_000.0

    // Benchmark 2: Real EasyPrivacy scriptlet parsing when staged in /tmp
    val scriptletSource =
      if (hasRealLists) {
        easyPrivacyFile.readText(StandardCharsets.UTF_8)
      } else {
        buildString {
          repeat(200) { idx ->
            append("site").append(idx).append(".example.com##+js(set, adFlag, false)\n")
          }
        }
      }
    var scriptletIndex = ScriptletRuleIndex.EMPTY
    val scriptletParseMs =
      measureNanoTime {
        scriptletIndex = ScriptletRuleIndex.parse(scriptletSource)
      } / 1_000_000.0

    val scriptletLookupMs =
      measureNanoTime {
        repeat(5_000) { idx ->
          scriptletIndex.matchForUrl("https://www.gnt${idx % 10}.com/story", genericHide = false)
        }
      } / 1_000_000.0

    // Benchmark 3: Policy resolution & PSL classification (10,000 calls each)
    val snapshot =
      AdBlockPolicySnapshot(
        globalEnabled = true,
        sitePolicies = (0 until 50).associate { "site$it.example.com" to (it % 2 == 0) },
      )
    val policyMs =
      measureNanoTime {
        repeat(10_000) { idx ->
          AdBlockPolicy.resolveProtection("https://m.site${idx % 60}.example.com/news", snapshot)
        }
      } / 1_000_000.0

    val pslMs =
      measureNanoTime {
        repeat(10_000) { idx ->
          RequestClassifier.classifyParty(
            "https://cdn${idx % 5}.doubleclick.net/a.js",
            "https://news${idx % 5}.example.co.uk/story",
          )
        }
      } / 1_000_000.0

    println(
      "P10_JVM_BENCHMARK real_tmp_lists=$hasRealLists validate_ms=${"%.2f".format(validateMs)} " +
        "sha256_avg_ms=${"%.2f".format(shaMs)} scriptlet_rules=${scriptletIndex.totalRuleCount} " +
        "scriptlet_parse_ms=${"%.2f".format(scriptletParseMs)} scriptlet_5k_lookup_ms=${"%.2f".format(scriptletLookupMs)} " +
        "policy_10k_ms=${"%.2f".format(policyMs)} psl_10k_ms=${"%.2f".format(pslMs)}"
    )

    assertTrue("Validation took unexpectedly long: $validateMs ms", validateMs < 5_000.0)
    assertTrue("Policy 10k resolution took too long: $policyMs ms", policyMs < 2_000.0)
    assertTrue("PSL 10k classification took too long: $pslMs ms", pslMs < 2_000.0)
  }
}
