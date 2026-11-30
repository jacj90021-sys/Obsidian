package com.example.engine.adblock

/**
 * Structured network-filtering decision returned by Brave's `adblock-rust` `BlockerResult`.
 */
data class AdBlockDecision(
  val matched: Boolean,
  val important: Boolean = false,
  val matchedFilter: String? = null,
  val exceptionRule: String? = null,
  val redirect: String? = null,
  val rewrittenUrl: String? = null,
) {
  val isException: Boolean
    get() = !matched && exceptionRule != null

  companion object {
    val NOT_MATCHED = AdBlockDecision(matched = false)
  }
}
