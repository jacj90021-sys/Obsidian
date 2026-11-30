package com.example.engine.security

import com.example.engine.adblock.AdBlockPolicy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Global anti-fingerprinting protection level configured by the user in Settings.
 */
enum class FingerprintProtectionLevel(
  val jsValue: String,
) {
  /**
   * Default P21 balanced mode: deterministic per-origin/per-session farbling on Canvas, WebGL
   * readbacks, and AudioContext; generalizes high-entropy WebGL renderer info and hardware metrics;
   * normalizes screen availability without breaking rendering, webfonts, audio, or responsive layouts.
   */
  STANDARD("standard"),

  /**
   * Maximum P21 protection: stronger noise budgets, suppresses `WEBGL_debug_renderer_info`
   * extension and debug shader extensions, restricts high-entropy font checks and ungranted
   * media-device enumeration, and tightens hardware/client-hint buckets.
   */
  STRICT("strict"),

  /**
   * Uses individual per-surface toggles configured by the user.
   */
  CUSTOM("custom"),
}

/**
 * Per-site override stored in Room `site_protection_policies` (`fingerprintMode`).
 */
enum class SiteFingerprintOverride(
  val storageValue: String,
) {
  DEFAULT("DEFAULT"),
  DISABLED("DISABLED"),
  STRICT("STRICT");

  companion object {
    fun fromStorage(raw: String?): SiteFingerprintOverride {
      return entries.firstOrNull { it.storageValue.equals(raw, ignoreCase = true) } ?: DEFAULT
    }
  }
}

data class FingerprintProtectionSettings(
  val level: FingerprintProtectionLevel = FingerprintProtectionLevel.STANDARD,
  val canvasEnabled: Boolean = true,
  val webGlEnabled: Boolean = true,
  val audioEnabled: Boolean = true,
  val fontsEnabled: Boolean = true,
  val navigatorDeviceEnabled: Boolean = true,
)

data class EffectiveFingerprintConfig(
  val strictMode: Boolean,
  val canvas: Boolean,
  val webGl: Boolean,
  val audio: Boolean,
  val fonts: Boolean,
  val navigatorDevice: Boolean,
) {
  val isAnyEnabled: Boolean
    get() = canvas || webGl || audio || fonts || navigatorDevice

  fun cacheTag(): String =
    "s=$strictMode:c=$canvas:w=$webGl:a=$audio:f=$fonts:n=$navigatorDevice"
}

data class ResolvedSiteFingerprintPolicy(
  val normalizedHost: String?,
  val matchedPolicyHost: String?,
  val overrideMode: SiteFingerprintOverride,
  val effectiveConfig: EffectiveFingerprintConfig,
)

object FingerprintPolicyResolver {
  fun resolveEffectiveConfig(
    settings: FingerprintProtectionSettings,
    siteOverride: SiteFingerprintOverride,
  ): EffectiveFingerprintConfig {
    return when (siteOverride) {
      SiteFingerprintOverride.DISABLED ->
        EffectiveFingerprintConfig(
          strictMode = false,
          canvas = false,
          webGl = false,
          audio = false,
          fonts = false,
          navigatorDevice = false,
        )
      SiteFingerprintOverride.STRICT ->
        EffectiveFingerprintConfig(
          strictMode = true,
          canvas = true,
          webGl = true,
          audio = true,
          fonts = true,
          navigatorDevice = true,
        )
      SiteFingerprintOverride.DEFAULT ->
        when (settings.level) {
          FingerprintProtectionLevel.STANDARD ->
            EffectiveFingerprintConfig(
              strictMode = false,
              canvas = true,
              webGl = true,
              audio = true,
              fonts = true,
              navigatorDevice = true,
            )
          FingerprintProtectionLevel.STRICT ->
            EffectiveFingerprintConfig(
              strictMode = true,
              canvas = true,
              webGl = true,
              audio = true,
              fonts = true,
              navigatorDevice = true,
            )
          FingerprintProtectionLevel.CUSTOM ->
            EffectiveFingerprintConfig(
              strictMode = false,
              canvas = settings.canvasEnabled,
              webGl = settings.webGlEnabled,
              audio = settings.audioEnabled,
              fonts = settings.fontsEnabled,
              navigatorDevice = settings.navigatorDeviceEnabled,
            )
        }
    }
  }

  fun resolveForUrl(
    urlOrHost: String?,
    settings: FingerprintProtectionSettings,
    siteOverrides: Map<String, SiteFingerprintOverride>,
  ): ResolvedSiteFingerprintPolicy {
    val host = AdBlockPolicy.normalizeTargetHost(urlOrHost)
      ?: return ResolvedSiteFingerprintPolicy(
        normalizedHost = null,
        matchedPolicyHost = null,
        overrideMode = SiteFingerprintOverride.DEFAULT,
        effectiveConfig = resolveEffectiveConfig(settings, SiteFingerprintOverride.DEFAULT),
      )

    val (matchedHost, matchedMode) = matchSiteOverride(host, siteOverrides)
    return ResolvedSiteFingerprintPolicy(
      normalizedHost = host,
      matchedPolicyHost = matchedHost,
      overrideMode = matchedMode,
      effectiveConfig = resolveEffectiveConfig(settings, matchedMode),
    )
  }

  private fun matchSiteOverride(
    normalizedHost: String,
    siteOverrides: Map<String, SiteFingerprintOverride>,
  ): Pair<String?, SiteFingerprintOverride> {
    if (siteOverrides.isEmpty()) return null to SiteFingerprintOverride.DEFAULT
    siteOverrides[normalizedHost]?.takeIf { it != SiteFingerprintOverride.DEFAULT }?.let {
      return normalizedHost to it
    }
    val isIpV4 = normalizedHost.all { it.isDigit() || it == '.' }
    val isIpV6 = normalizedHost.contains(':')
    if (isIpV4 || isIpV6 || !normalizedHost.contains('.')) {
      return null to SiteFingerprintOverride.DEFAULT
    }
    val labels = normalizedHost.split('.')
    for (i in 1 until labels.size - 1) {
      val candidate = labels.subList(i, labels.size).joinToString(".")
      val mode = siteOverrides[candidate]
      if (mode != null && mode != SiteFingerprintOverride.DEFAULT) {
        return candidate to mode
      }
    }
    return null to SiteFingerprintOverride.DEFAULT
  }
}

/**
 * Generates deterministic, per-origin, session-isolated 64-bit hex seeds for anti-fingerprinting
 * farbling.
 *
 * Isolation guarantees:
 * - Normal tabs share an ephemeral process-lifetime random salt (consistent across reloads and
 *   same-origin tabs until the user triggers Burn).
 * - Unrelated origins (`a.example` vs `b.example`) derive cryptographically distinct SHA-256 seeds.
 * - Private tabs receive an isolated per-tab random salt destroyed on tab close, renderer exit,
 *   Burn, or browser teardown — ensuring zero correlation between normal and private tabs on the
 *   same origin.
 */
class FingerprintSeedProvider(
  private val secureRandom: SecureRandom = SecureRandom(),
) {
  private val normalSessionSalt = AtomicReference(nextRandomSalt())
  private val privateTabSalts = ConcurrentHashMap<String, ByteArray>()

  fun deriveSeedHex(tabId: String, isPrivate: Boolean, origin: String): String {
    val cleanOrigin = origin.trim().lowercase()
    val salt =
      if (isPrivate) {
        privateTabSalts.computeIfAbsent(tabId) { nextRandomSalt() }
      } else {
        normalSessionSalt.get()
      }

    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("obsidian-fp-v1|".toByteArray(StandardCharsets.UTF_8))
    digest.update(
      (if (isPrivate) "priv:$tabId|" else "norm|").toByteArray(StandardCharsets.UTF_8)
    )
    digest.update(cleanOrigin.toByteArray(StandardCharsets.UTF_8))
    digest.update('|'.code.toByte())
    digest.update(salt)
    val hash = digest.digest()

    val sb = StringBuilder(16)
    for (i in 0 until 8) {
      val b = hash[i].toInt() and 0xFF
      if (b < 0x10) sb.append('0')
      sb.append(b.toString(16))
    }
    return sb.toString()
  }

  fun hasPrivateSaltForTest(tabId: String): Boolean = privateTabSalts.containsKey(tabId)

  fun clearPrivateTab(tabId: String) {
    privateTabSalts.remove(tabId)?.fill(0)
  }

  fun clearAllPrivateTabs() {
    val keys = privateTabSalts.keys.toList()
    keys.forEach(::clearPrivateTab)
  }

  fun rotateNormalSaltAndClearPrivate() {
    val prev = normalSessionSalt.getAndSet(nextRandomSalt())
    prev.fill(0)
    clearAllPrivateTabs()
  }

  private fun nextRandomSalt(): ByteArray {
    val bytes = ByteArray(32)
    secureRandom.nextBytes(bytes)
    return bytes
  }
}
