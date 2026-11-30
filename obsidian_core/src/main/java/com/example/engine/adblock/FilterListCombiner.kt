package com.example.engine.adblock

data class StoredFilterListContent(
  val id: String,
  val text: String,
  val ruleCount: Int,
)

data class CombinedFilterRules(
  val combinedText: String,
  val listIds: List<String>,
  val totalRuleCount: Int,
)

/**
 * Deterministically combines validated filter-list contents with explicit list-boundary comments
 * and normalized newline separators so adjacent list rules never merge across list boundaries.
 */
object FilterListCombiner {
  fun combine(lists: List<StoredFilterListContent>): CombinedFilterRules? {
    val nonEmpty = lists.filter { it.text.isNotBlank() && it.ruleCount > 0 }
    if (nonEmpty.isEmpty()) return null

    val builder = StringBuilder()
    val ids = mutableListOf<String>()
    var totalRules = 0

    nonEmpty.forEachIndexed { index, item ->
      if (index > 0) {
        builder.append('\n')
      }
      builder.append("! === Obsidian Filter List Boundary: ")
      builder.append(item.id)
      builder.append(" (")
      builder.append(item.ruleCount)
      builder.append(" active rules) ===\n")
      val trimmedEnd = item.text.trimEnd('\r', '\n')
      builder.append(trimmedEnd)
      builder.append('\n')
      ids.add(item.id)
      totalRules += item.ruleCount
    }

    return CombinedFilterRules(
      combinedText = builder.toString(),
      listIds = ids,
      totalRuleCount = totalRules,
    )
  }
}
