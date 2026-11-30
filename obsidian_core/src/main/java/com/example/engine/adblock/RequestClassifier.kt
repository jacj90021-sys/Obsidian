package com.example.engine.adblock

import java.net.IDN
import java.net.InetAddress
import java.util.Locale

enum class PartyRelationship {
  FIRST_PARTY,
  THIRD_PARTY,
  UNKNOWN,
}

/**
 * PSL-aware request party classifier and conservative [android.webkit.WebResourceRequest]
 * metadata extractor for Android System WebView.
 *
 * Limitations:
 * - Android WebView does not expose Chromium's `net::registry_controlled_domains` or full
 *   `blink::mojom::ResourceType`. Kotlin-side classification uses a compact Public Suffix rule
 *   evaluator (multi-part ICANN/private suffixes, wildcards, exceptions, IPv4/IPv6, localhost),
 *   while `adblock-rust` evaluates `$third-party` using its embedded full Mozilla PSL (`addr`/`psl`).
 * - Nested cross-origin `<iframe>` requests inherit the tab's top-level URL when WebView omits
 *   frame ancestry or `Referer`, which is a known WebView API limitation.
 */
object RequestClassifier {

  private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
  private val HOST_LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

  private val MULTI_PART_PUBLIC_SUFFIXES: Set<String> =
    hashSetOf(
      // UK
      "co.uk", "org.uk", "me.uk", "net.uk", "ltd.uk", "plc.uk", "ac.uk", "gov.uk", "sch.uk",
      "nhs.uk", "police.uk", "mod.uk",
      // Australia
      "com.au", "net.au", "org.au", "edu.au", "gov.au", "asn.au", "id.au",
      // Japan
      "co.jp", "ne.jp", "or.jp", "ac.jp", "ad.jp", "ed.jp", "go.jp", "gr.jp", "lg.jp",
      // Brazil
      "com.br", "org.br", "net.br", "gov.br", "edu.br", "mil.br",
      // China / HK / TW
      "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
      "com.hk", "org.hk", "net.hk", "edu.hk", "gov.hk", "idv.hk",
      "com.tw", "org.tw", "net.tw", "edu.tw", "gov.tw", "idv.tw",
      // India / NZ / ZA / SG / KR / MY / PH / VN / TH / ID / IL
      "co.in", "net.in", "org.in", "gen.in", "firm.in", "ind.in", "ac.in", "gov.in",
      "co.nz", "net.nz", "org.nz", "govt.nz", "ac.nz", "geek.nz", "maori.nz",
      "co.za", "org.za", "net.za", "gov.za", "ac.za", "web.za",
      "com.sg", "org.sg", "net.sg", "edu.sg", "gov.sg", "per.sg",
      "co.kr", "ne.kr", "or.kr", "go.kr", "re.kr", "pe.kr",
      "com.my", "org.my", "net.my", "edu.my", "gov.my",
      "com.ph", "org.ph", "net.ph", "gov.ph", "edu.ph",
      "com.vn", "org.vn", "net.vn", "edu.vn", "gov.vn",
      "co.th", "or.th", "ac.th", "go.th", "in.th",
      "co.id", "or.id", "ac.id", "go.id", "web.id", "my.id",
      "co.il", "org.il", "net.il", "ac.il", "gov.il", "muni.il",
      // Europe / Americas / Middle East / Africa
      "com.mx", "org.mx", "net.mx", "gob.mx", "edu.mx",
      "com.ar", "org.ar", "net.ar", "gov.ar", "gob.ar", "edu.ar",
      "com.co", "org.co", "net.co", "gov.co", "edu.co",
      "com.pe", "org.pe", "net.pe", "gob.pe",
      "com.ve", "co.ve", "org.ve", "net.ve",
      "com.tr", "org.tr", "net.tr", "gov.tr", "edu.tr", "gen.tr", "web.tr",
      "com.ua", "org.ua", "net.ua", "gov.ua", "edu.ua", "in.ua", "kiev.ua",
      "com.pl", "org.pl", "net.pl", "gov.pl", "edu.pl", "waw.pl",
      "com.es", "org.es", "nom.es", "edu.es", "gob.es",
      "co.at", "or.at", "ac.at", "gv.at",
      "co.hu", "org.hu", "gov.hu",
      "com.ru", "org.ru", "net.ru", "pp.ru",
      "com.eg", "org.eg", "net.eg", "edu.eg", "gov.eg",
      "com.sa", "org.sa", "net.sa", "edu.sa", "gov.sa",
      "com.ae", "org.ae", "net.ae", "ac.ae", "gov.ae",
      "co.ke", "or.ke", "ac.ke", "go.ke",
      "co.ug", "or.ug", "ac.ug", "go.ug",
      "co.tz", "or.tz", "ac.tz", "go.tz",
      "com.ng", "org.ng", "net.ng", "edu.ng", "gov.ng",
      // Common multi-tenant / private public suffixes
      "github.io", "gitlab.io", "pages.dev", "workers.dev", "r2.dev",
      "blogspot.com", "wordpress.com", "appspot.com", "cloudfront.net",
      "herokuapp.com", "azurewebsites.net", "firebaseapp.com", "web.app",
      "netlify.app", "vercel.app", "fly.dev", "glitch.me",
      "s3.amazonaws.com", "eu.org", "js.org", "co.nl", "com.de",
    )

  // Wildcard public suffix parents (`*.suffix`), e.g. `*.ck`, `*.bd`, `*.kawasaki.jp`.
  private val WILDCARD_SUFFIX_PARENTS: Set<String> =
    hashSetOf("bd", "bn", "ck", "er", "fk", "jm", "kh", "mm", "np", "pg", "ye", "zw", "kawasaki.jp")

  // Public suffix exception rules (`!domain`), overriding matching wildcard rules.
  private val PUBLIC_SUFFIX_EXCEPTIONS: Set<String> =
    hashSetOf("www.ck", "city.kawasaki.jp")

  private val SCRIPT_EXTENSIONS = setOf("js", "mjs", "cjs")
  private val STYLE_EXTENSIONS = setOf("css")
  private val FONT_EXTENSIONS = setOf("woff", "woff2", "ttf", "otf", "eot")
  private val IMAGE_EXTENSIONS =
    setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp", "apng", "jxl")
  private val MEDIA_EXTENSIONS =
    setOf("mp4", "webm", "mp3", "m4a", "ogg", "opus", "wav", "m3u8", "mpd", "aac", "flac", "oga", "m4v", "mov")

  /**
   * Classifies whether [requestUrl] is first-party, third-party, or unknown relative to
   * [topLevelPageUrl].
   */
  fun classifyParty(requestUrl: String?, topLevelPageUrl: String?): PartyRelationship {
    return classifyParty(requestUrl, topLevelPageUrl, headers = null)
  }

  /**
   * Classifies request party relationship using [topLevelPageUrl], falling back to `Referer`,
   * `Origin`, and Chromium Fetch Metadata (`Sec-Fetch-Site`) when [topLevelPageUrl] is absent
   * or `Referrer-Policy: no-referrer` strips referrer headers.
   */
  fun classifyParty(
    requestUrl: String?,
    topLevelPageUrl: String?,
    headers: Map<String, String>?,
  ): PartyRelationship {
    val reqHost = extractNormalizedHostSupportingWebSocket(requestUrl) ?: return PartyRelationship.UNKNOWN
    val resolvedSource =
      topLevelPageUrl?.takeIf { extractNormalizedHostSupportingWebSocket(it) != null }
        ?: findHeaderIgnoreCase(headers, "Referer")?.takeIf { extractNormalizedHostSupportingWebSocket(it) != null }
        ?: findHeaderIgnoreCase(headers, "Origin")?.takeIf { extractNormalizedHostSupportingWebSocket(it) != null }

    if (resolvedSource != null) {
      val topHost =
        extractNormalizedHostSupportingWebSocket(resolvedSource) ?: return PartyRelationship.UNKNOWN
      val reqIp = normalizeIpHost(reqHost)
      val topIp = normalizeIpHost(topHost)
      if (reqIp != null || topIp != null) {
        return if (reqIp != null && topIp != null && reqIp == topIp) {
          PartyRelationship.FIRST_PARTY
        } else {
          PartyRelationship.THIRD_PARTY
        }
      }

      val reqReg = extractRegistrableDomain(reqHost) ?: return PartyRelationship.UNKNOWN
      val topReg = extractRegistrableDomain(topHost) ?: return PartyRelationship.UNKNOWN
      return if (reqReg == topReg) {
        PartyRelationship.FIRST_PARTY
      } else {
        PartyRelationship.THIRD_PARTY
      }
    }

    return when (findHeaderIgnoreCase(headers, "Sec-Fetch-Site")?.lowercase(Locale.US)?.trim()) {
      "cross-site" -> PartyRelationship.THIRD_PARTY
      "same-origin", "same-site" -> PartyRelationship.FIRST_PARTY
      else -> PartyRelationship.UNKNOWN
    }
  }

  /**
   * Trims a full URL `Referer` down to its `scheme://host[:port]/` origin when the target request
   * crosses an eTLD+1 site boundary, reducing path/query referrer leakage on rewritten subresources.
   */
  fun trimRefererOriginIfCrossSite(refererUrl: String?, targetUrl: String): String? {
    val clean = refererUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val party = classifyParty(clean, targetUrl)
    if (party != PartyRelationship.THIRD_PARTY) {
      return clean
    }
    val schemeEnd = clean.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = clean.substring(0, schemeEnd).lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") return null
    val host = extractNormalizedHost(clean) ?: return null
    val authStart = schemeEnd + 3
    var authEnd = clean.length
    for (i in authStart until clean.length) {
      val ch = clean[i]
      if (ch == '/' || ch == '?' || ch == '#') {
        authEnd = i
        break
      }
    }
    val authority = clean.substring(authStart, authEnd).substringAfterLast('@')
    val portSuffix =
      if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        if (close > 0 && close + 1 < authority.length && authority[close + 1] == ':') {
          authority.substring(close + 1)
        } else {
          ""
        }
      } else {
        val colon = authority.indexOf(':')
        if (colon > 0) authority.substring(colon) else ""
      }
    val formattedHost = if (host.contains(':')) "[$host]" else host
    return "$scheme://$formattedHost$portSuffix/"
  }

  /**
   * Extracts a normalized lowercase ASCII host (domain, IPv4, or unbracketed IPv6) from an
   * `http://` or `https://` URL, returning `null` for blank, malformed, or hostless URLs.
   */
  fun extractNormalizedHost(url: String?): String? {
    return extractNormalizedHostInternal(url, allowWebSocket = false)
  }

  /**
   * Extracts a normalized lowercase ASCII host from `http://`, `https://`, `ws://`, or `wss://`
   * URLs while keeping [extractNormalizedHost] strictly HTTP(S)-only.
   */
  fun extractNormalizedHostSupportingWebSocket(url: String?): String? {
    return extractNormalizedHostInternal(url, allowWebSocket = true)
  }

  private fun extractNormalizedHostInternal(url: String?, allowWebSocket: Boolean): String? {
    if (url.isNullOrBlank()) return null
    val trimmed = url.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return null

    val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.US)
    val allowedScheme =
      scheme == "http" || scheme == "https" || (allowWebSocket && (scheme == "ws" || scheme == "wss"))
    if (!allowedScheme) return null

    val authStart = schemeEnd + 3
    if (authStart >= trimmed.length) return null

    var authEnd = trimmed.length
    for (i in authStart until trimmed.length) {
      val ch = trimmed[i]
      if (ch == '/' || ch == '?' || ch == '#') {
        authEnd = i
        break
      }
    }
    if (authEnd <= authStart) return null

    var authority = trimmed.substring(authStart, authEnd)
    val atIdx = authority.lastIndexOf('@')
    if (atIdx >= 0) {
      authority = authority.substring(atIdx + 1)
    }
    if (authority.isEmpty()) return null

    val rawHost =
      if (authority.startsWith("[")) {
        val closeBracket = authority.indexOf(']')
        if (closeBracket <= 1) return null
        val afterBracket = authority.substring(closeBracket + 1)
        if (afterBracket.isNotEmpty() && !afterBracket.startsWith(":")) return null
        authority.substring(1, closeBracket)
      } else {
        val colonIdx = authority.indexOf(':')
        if (colonIdx == 0) return null
        if (colonIdx > 0) {
          val portStr = authority.substring(colonIdx + 1)
          if (portStr.isEmpty() || portStr.any { !it.isDigit() }) return null
          authority.substring(0, colonIdx)
        } else {
          authority
        }
      }

    val stripped = rawHost.trimEnd('.')
    if (stripped.isEmpty()) return null

    // Reject whitespace or control characters in host
    for (ch in stripped) {
      if (ch <= ' ' || ch == '\\') return null
    }

    val asciiHost =
      if (stripped.any { it.code > 127 }) {
        try {
          IDN.toASCII(stripped, IDN.ALLOW_UNASSIGNED)
        } catch (_: IllegalArgumentException) {
          return null
        }
      } else {
        stripped
      }

    val lower = asciiHost.lowercase(Locale.US)
    if (normalizeIpHost(lower) != null) {
      return lower
    }
    if (!isValidDomainSyntax(lower)) {
      return null
    }
    return lower
  }

  /**
   * Computes the PSL-aware registrable domain (eTLD+1) for a valid domain [normalizedHost].
   * Returns `null` for IP addresses, empty/malformed hosts, or bare public suffixes (e.g. `co.uk`).
   */
  fun extractRegistrableDomain(normalizedHost: String): String? {
    val host = normalizedHost.trim().trimEnd('.').lowercase(Locale.US)
    if (host.isEmpty() || normalizeIpHost(host) != null || !isValidDomainSyntax(host)) {
      return null
    }

    if (host == "localhost") {
      return "localhost"
    }

    val labels = host.split('.')
    if (labels.size == 1) {
      // Single-label non-localhost host (e.g., intranet hostname) has no standard PSL TLD
      return host
    }

    if (labels.last() == "localhost") {
      // RFC 6761: treat `localhost` as the public suffix; `sub.localhost` -> `sub.localhost`
      return "${labels[labels.size - 2]}.localhost"
    }

    val publicSuffixLabels = findPublicSuffixLabelCount(labels)
    if (labels.size <= publicSuffixLabels) {
      // Host itself is a bare public suffix (e.g., `co.uk`, `com`)
      return null
    }

    val startIndex = labels.size - (publicSuffixLabels + 1)
    return labels.subList(startIndex, labels.size).joinToString(".")
  }

  /**
   * Conservatively infers an `adblock-rust` resource type string from [android.webkit.WebResourceRequest]
   * metadata without inventing unsupported types or misclassifying ambiguous requests.
   */
  fun inferResourceType(
    isForMainFrame: Boolean,
    url: String,
    headers: Map<String, String>?,
  ): String {
    if (isForMainFrame) {
      return "document"
    }

    val secFetchDest = findHeaderIgnoreCase(headers, "Sec-Fetch-Dest")?.lowercase(Locale.US)?.trim()
    when (secFetchDest) {
      "iframe", "frame", "fencedframe" -> return "subdocument"
      "script", "worker", "sharedworker", "serviceworker", "audioworklet", "paintworklet" ->
        return "script"
      "style", "xslt" -> return "stylesheet"
      "image" -> return "image"
      "font" -> return "font"
      "audio", "video", "track" -> return "media"
      "object", "embed" -> return "object"
      "ping" -> return "ping"
      "document" -> return "document"
      "empty" -> {
        val xrw = findHeaderIgnoreCase(headers, "X-Requested-With")
        if (xrw.equals("XMLHttpRequest", ignoreCase = true)) {
          return "xmlhttprequest"
        }
        val secFetchMode =
          findHeaderIgnoreCase(headers, "Sec-Fetch-Mode")?.lowercase(Locale.US)?.trim()
        val ext = extractPathExtension(url)
        val isStaticResourceExtension =
          ext in SCRIPT_EXTENSIONS ||
            ext in STYLE_EXTENSIONS ||
            ext in FONT_EXTENSIONS ||
            ext in IMAGE_EXTENSIONS ||
            ext in MEDIA_EXTENSIONS
        if ((secFetchMode == "cors" || secFetchMode == "same-origin") && !isStaticResourceExtension) {
          return "xmlhttprequest"
        }
        val accept = findHeaderIgnoreCase(headers, "Accept")?.lowercase(Locale.US)
        if (accept != null && accept.contains("application/json") && !isStaticResourceExtension) {
          return "xmlhttprequest"
        }
        if (ext == null) {
          return "other"
        }
      }
    }

    if (
      findHeaderIgnoreCase(headers, "Upgrade").equals("websocket", ignoreCase = true) ||
        findHeaderIgnoreCase(headers, "Sec-WebSocket-Key") != null ||
        url.startsWith("ws://", ignoreCase = true) ||
        url.startsWith("wss://", ignoreCase = true)
    ) {
      return "websocket"
    }

    val xRequestedWith = findHeaderIgnoreCase(headers, "X-Requested-With")
    if (xRequestedWith.equals("XMLHttpRequest", ignoreCase = true)) {
      return "xmlhttprequest"
    }

    val extension = extractPathExtension(url)
    val accept = findHeaderIgnoreCase(headers, "Accept")?.lowercase(Locale.US)
    if (accept != null && !accept.contains("text/html")) {
      if (accept.contains("text/css")) return "stylesheet"
      if (accept.contains("image/")) return "image"
      if (accept.contains("application/javascript") || accept.contains("text/javascript")) {
        return "script"
      }
      if (accept.contains("font/") || accept.contains("application/font")) return "font"
      if (accept.contains("audio/") || accept.contains("video/")) return "media"
      if (accept.contains("application/json") && extension == null) return "xmlhttprequest"
    }

    return when {
      extension in SCRIPT_EXTENSIONS -> "script"
      extension in STYLE_EXTENSIONS -> "stylesheet"
      extension in FONT_EXTENSIONS -> "font"
      extension in IMAGE_EXTENSIONS -> "image"
      extension in MEDIA_EXTENSIONS -> "media"
      else -> "other"
    }
  }

  fun findHeaderIgnoreCase(headers: Map<String, String>?, targetName: String): String? {
    if (headers.isNullOrEmpty()) return null
    headers[targetName]?.let { return it }
    for ((key, value) in headers) {
      if (key.equals(targetName, ignoreCase = true)) {
        return value
      }
    }
    return null
  }

  private fun findPublicSuffixLabelCount(labels: List<String>): Int {
    // 1. Check exception rules (!label.suffix) -> prevailing rule has one fewer label
    for (i in 0 until labels.size - 1) {
      val candidate = labels.subList(i, labels.size).joinToString(".")
      if (candidate in PUBLIC_SUFFIX_EXCEPTIONS) {
        return (labels.size - i - 1).coerceAtLeast(1)
      }
    }

    // 2. Check exact multi-part suffixes from longest to shortest
    for (i in 0 until labels.size - 1) {
      val candidate = labels.subList(i, labels.size).joinToString(".")
      if (candidate in MULTI_PART_PUBLIC_SUFFIXES) {
        return labels.size - i
      }
    }

    // 3. Check wildcard suffix parents (*.parent)
    for (i in 1 until labels.size) {
      val parent = labels.subList(i, labels.size).joinToString(".")
      if (parent in WILDCARD_SUFFIX_PARENTS) {
        return labels.size - i + 1
      }
    }

    // 4. Default single-label ICANN TLD
    return 1
  }

  private fun normalizeIpHost(host: String): String? {
    val ipv4Match = IPV4_REGEX.matchEntire(host)
    if (ipv4Match != null) {
      for (idx in 1..4) {
        val part = ipv4Match.groupValues[idx].toIntOrNull() ?: return null
        if (part !in 0..255) return null
      }
      return host
    }

    if (host.contains(':')) {
      return try {
        val addr = InetAddress.getByName(host)
        addr.hostAddress?.lowercase(Locale.US)
      } catch (_: Exception) {
        null
      }
    }

    return null
  }

  private fun isValidDomainSyntax(host: String): Boolean {
    if (host.length > 253) return false
    val labels = host.split('.')
    if (labels.any { !HOST_LABEL_REGEX.matches(it) }) {
      return false
    }
    // Reject all-numeric final TLD label (e.g. malformed IPv4 like `999.999.999.999`)
    val last = labels.last()
    if (last.all { it.isDigit() }) {
      return false
    }
    return true
  }

  private fun extractPathExtension(url: String): String? {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return null
    val pathStart = url.indexOf('/', startIndex = schemeEnd + 3)
    if (pathStart < 0) return null
    val endIdx =
      url.indexOfAny(charArrayOf('?', '#'), startIndex = pathStart).let {
        if (it < 0) url.length else it
      }
    val path = url.substring(pathStart, endIdx)
    val lastSlash = path.lastIndexOf('/')
    val fileName = if (lastSlash >= 0) path.substring(lastSlash + 1) else path
    val dotIdx = fileName.lastIndexOf('.')
    if (dotIdx <= 0 || dotIdx == fileName.lastIndex) return null
    return fileName.substring(dotIdx + 1).lowercase(Locale.US)
  }
}
