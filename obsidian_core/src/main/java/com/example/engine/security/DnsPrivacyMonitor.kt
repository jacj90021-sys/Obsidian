package com.example.engine.security

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.VisibleForTesting
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PrivateDnsMode {
  STRICT_HOSTNAME,
  OPPORTUNISTIC,
  OFF,
  UNKNOWN,
}

data class DnsPrivacyStatus(
  val isConnected: Boolean = false,
  val privateDnsMode: PrivateDnsMode = PrivateDnsMode.UNKNOWN,
  val privateDnsServerName: String? = null,
  val dnsServerCount: Int = 0,
  val isMetered: Boolean? = null,
  val networkEpoch: Long = 0L,
)

/**
 * Observes Android's active default network and Private DNS (`LinkProperties.isPrivateDnsActive` /
 * `privateDnsServerName` on API 28+) via `ConnectivityManager.registerDefaultNetworkCallback`.
 *
 * Important technical scope note:
 * - Android System WebView uses Chromium's internal network stack and inherits OS Private DNS
 *   (DNS-over-TLS when Strict/Opportunistic is active on Android 9+).
 * - WebView does NOT expose an API for configuring a custom in-app DoH/DoT resolver inside Blink,
 *   and Obsidian does not route traffic through an unverified local MITM/DoH proxy.
 * - On network or DNS provider transitions, this monitor increments [DnsPrivacyStatus.networkEpoch]
 *   and invokes registered flush listeners so stale connection state is cleared cleanly without
 *   weakening TLS verification.
 */
class DnsPrivacyMonitor(
  private val context: Context,
) {
  private val _statusFlow = MutableStateFlow(DnsPrivacyStatus())
  val statusFlow: StateFlow<DnsPrivacyStatus> = _statusFlow.asStateFlow()

  private val flushListeners = CopyOnWriteArraySet<(DnsPrivacyStatus) -> Unit>()
  private val epochCounter = AtomicLong(0L)
  private val lock = Any()
  private var registeredCallback: ConnectivityManager.NetworkCallback? = null

  fun start() {
    synchronized(lock) {
      if (registeredCallback != null) return
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return
      refreshCurrentSnapshot(cm, notifyEpochChange = false)
      val callback =
        object : ConnectivityManager.NetworkCallback() {
          override fun onAvailable(network: Network) {
            refreshCurrentSnapshot(cm, notifyEpochChange = true)
          }

          override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            updateStatus(buildStatusFrom(connected = true, linkProperties = linkProperties, capabilities = cm.getNetworkCapabilities(network)), forceEpochAdvance = true)
          }

          override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            updateStatus(buildStatusFrom(connected = true, linkProperties = cm.getLinkProperties(network), capabilities = networkCapabilities), forceEpochAdvance = false)
          }

          override fun onLost(network: Network) {
            val active = cm.activeNetwork
            if (active == null || active == network) {
              updateStatus(
                DnsPrivacyStatus(
                  isConnected = false,
                  privateDnsMode = PrivateDnsMode.UNKNOWN,
                  privateDnsServerName = null,
                  dnsServerCount = 0,
                  isMetered = null,
                  networkEpoch = epochCounter.incrementAndGet(),
                ),
                forceEpochAdvance = false,
              )
            } else {
              refreshCurrentSnapshot(cm, notifyEpochChange = true)
            }
          }
        }
      try {
        cm.registerDefaultNetworkCallback(callback)
        registeredCallback = callback
      } catch (_: Throwable) {
        registeredCallback = null
      }
    }
  }

  fun stop() {
    synchronized(lock) {
      val callback = registeredCallback ?: return
      registeredCallback = null
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      try {
        cm?.unregisterNetworkCallback(callback)
      } catch (_: Throwable) {
        // Ignore already-unregistered callbacks.
      }
    }
  }

  fun addNetworkTransitionListener(listener: (DnsPrivacyStatus) -> Unit) {
    flushListeners.add(listener)
  }

  fun removeNetworkTransitionListener(listener: (DnsPrivacyStatus) -> Unit) {
    flushListeners.remove(listener)
  }

  internal fun refreshCurrentSnapshot(
    cm: ConnectivityManager? =
      context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager,
    notifyEpochChange: Boolean = false,
  ) {
    if (cm == null) return
    val active =
      try {
        cm.activeNetwork
      } catch (_: Throwable) {
        null
      }
    if (active == null) {
      updateStatus(
        DnsPrivacyStatus(
          isConnected = false,
          privateDnsMode = PrivateDnsMode.UNKNOWN,
          privateDnsServerName = null,
          dnsServerCount = 0,
          isMetered = null,
          networkEpoch = if (notifyEpochChange) epochCounter.incrementAndGet() else epochCounter.get(),
        ),
        forceEpochAdvance = false,
      )
      return
    }
    val linkProps =
      try {
        cm.getLinkProperties(active)
      } catch (_: Throwable) {
        null
      }
    val caps =
      try {
        cm.getNetworkCapabilities(active)
      } catch (_: Throwable) {
        null
      }
    updateStatus(
      buildStatusFrom(connected = true, linkProperties = linkProps, capabilities = caps),
      forceEpochAdvance = notifyEpochChange,
    )
  }

  @VisibleForTesting
  fun updateFromLinkPropertiesForTest(
    connected: Boolean,
    linkProperties: LinkProperties?,
    capabilities: NetworkCapabilities? = null,
    advanceEpoch: Boolean = true,
  ) {
    updateStatus(
      buildStatusFrom(connected = connected, linkProperties = linkProperties, capabilities = capabilities),
      forceEpochAdvance = advanceEpoch,
    )
  }

  private fun buildStatusFrom(
    connected: Boolean,
    linkProperties: LinkProperties?,
    capabilities: NetworkCapabilities?,
  ): DnsPrivacyStatus {
    if (!connected) {
      return DnsPrivacyStatus(
        isConnected = false,
        privateDnsMode = PrivateDnsMode.UNKNOWN,
        privateDnsServerName = null,
        dnsServerCount = 0,
        isMetered = null,
        networkEpoch = epochCounter.get(),
      )
    }

    val dnsServers = linkProperties?.dnsServers?.size ?: 0
    val isMetered =
      capabilities?.let { !it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }

    val (mode, serverName) =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && linkProperties != null) {
        val active = linkProperties.isPrivateDnsActive
        val server = linkProperties.privateDnsServerName?.trim()?.takeIf { it.isNotEmpty() }
        when {
          active && server != null -> PrivateDnsMode.STRICT_HOSTNAME to server
          active -> PrivateDnsMode.OPPORTUNISTIC to null
          else -> PrivateDnsMode.OFF to null
        }
      } else {
        PrivateDnsMode.UNKNOWN to null
      }

    return DnsPrivacyStatus(
      isConnected = true,
      privateDnsMode = mode,
      privateDnsServerName = serverName,
      dnsServerCount = dnsServers,
      isMetered = isMetered,
      networkEpoch = epochCounter.get(),
    )
  }

  private fun updateStatus(candidate: DnsPrivacyStatus, forceEpochAdvance: Boolean) {
    val previous = _statusFlow.value
    val meaningfulChange =
      previous.isConnected != candidate.isConnected ||
        previous.privateDnsMode != candidate.privateDnsMode ||
        previous.privateDnsServerName != candidate.privateDnsServerName ||
        previous.dnsServerCount != candidate.dnsServerCount
    val nextEpoch =
      if (forceEpochAdvance || meaningfulChange) {
        epochCounter.incrementAndGet()
      } else {
        candidate.networkEpoch.coerceAtLeast(previous.networkEpoch)
      }
    val updated = candidate.copy(networkEpoch = nextEpoch)
    _statusFlow.value = updated
    if (forceEpochAdvance || meaningfulChange) {
      for (listener in flushListeners) {
        try {
          listener(updated)
        } catch (_: Throwable) {
          // Keep network monitor resilient to listener failures.
        }
      }
    }
  }
}
