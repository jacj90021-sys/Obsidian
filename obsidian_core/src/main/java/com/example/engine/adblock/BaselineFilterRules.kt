package com.example.engine.adblock

/**
 * Small, deterministic baseline filter rule fixture for initial-install fallback (until downloaded
 * filter lists such as EasyList/EasyPrivacy are persisted) and native integration verification.
 */
object BaselineFilterRules {
  const val FIXTURE_ID: String = "p3-baseline-fixture-v1"

  val RULES: String =
    """
    ! Obsidian P3 baseline native integration fixture
    ||ads.example.com^
    ||tracker.example.net^${'$'}third-party
    @@||allowed.ads.example.com^
    ||forced.tracker.example.com^${'$'}important
    @@||forced.tracker.example.com^
    """.trimIndent()
}
