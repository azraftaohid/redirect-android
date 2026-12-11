package me.azraftaohid.redirect.domain.model

/**
 * An import interrupted by an automatic session end (D23). Held in memory only and never holds credentials.
 * [items] carry their client-assigned slugs, so a resume re-sends exactly the same rows from [uncertainChunk].
 * [partial] is the merged server report for the first [processedCount] items.
 */
data class PendingImport(
  val baseUrl: String,
  val items: List<ImportLinkInput>,
  val onConflict: ImportConflictMode,
  val processedCount: Int,
  val uncertainChunk: IntRange,
  val partial: ImportLinksResponse,
)
