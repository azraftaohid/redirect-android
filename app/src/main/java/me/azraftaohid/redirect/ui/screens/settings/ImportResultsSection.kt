package me.azraftaohid.redirect.ui.screens.settings

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.R
import me.azraftaohid.redirect.domain.model.ImportLinksResponse
import me.azraftaohid.redirect.domain.model.ImportRowResult
import me.azraftaohid.redirect.ui.components.COPIED_LABEL
import me.azraftaohid.redirect.ui.components.CopyIcon
import me.azraftaohid.redirect.ui.components.rememberCopyConfirmation
import me.azraftaohid.redirect.ui.theme.LocalSemanticColors
import me.azraftaohid.redirect.ui.theme.MonoFontFamily

@Composable
fun ImportResultsSection(
  result: ImportLinksResponse,
  importError: String?,
  isWideLayout: Boolean,
  modifier: Modifier = Modifier,
  remainingRetryCount: Int = 0,
  onRetryFailedRows: (() -> Unit)? = null,
) {
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  val semantic = LocalSemanticColors.current

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Surface(
      color = if (importError == null) semantic.successBg else semantic.warningBg,
      border = BorderStroke(1.dp, if (importError == null) semantic.successBorder else semantic.warningBorder),
      shape = MaterialTheme.shapes.medium,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.Top,
        ) {
          Icon(
            imageVector = if (importError == null) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
            contentDescription = null,
            tint = if (importError == null) semantic.successText else semantic.warningText,
            modifier = Modifier.size(20.dp),
          )
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = if (importError == null) "Import Complete" else "Import Interrupted",
              style = MaterialTheme.typography.titleSmall,
              color = if (importError == null) semantic.successText else semantic.warningText,
            )
            Text(
              text = importError ?: "Processed ${result.summary.total} link row(s).",
              style = MaterialTheme.typography.bodySmall,
              color = if (importError == null) semantic.successText else semantic.warningText,
            )
          }
        }
        if (importError != null && remainingRetryCount > 0 && onRetryFailedRows != null) {
          Button(
            onClick = onRetryFailedRows,
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("import_retry_failed_button"),
          ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Retry Remaining ($remainingRetryCount)")
          }
        }
      }
    }

    val skippedRows = result.results.filter { it.status == "skipped" }
    val existingSlugs = skippedRows.filter {
      it.reason == "slug_exists"
    }.mapNotNull { it.slug?.takeIf(String::isNotBlank) }
    val dupBatchSlugs = skippedRows.filter {
      it.reason == "duplicate_in_batch"
    }.mapNotNull { it.slug?.takeIf(String::isNotBlank) }
    // Rows an interrupted attempt of this import already created: not pre-existing links (§6.2 step 4).
    val interruptedRows = skippedRows.filter { it.reason == ImportViewModel.INTERRUPTED_ATTEMPT_REASON }
    val interruptedSlugs = interruptedRows.mapNotNull { it.slug?.takeIf(String::isNotBlank) }
    val fallbackSkipped = if (skippedRows.isEmpty()) result.skippedSlugs else emptyList()
    val skippedCount = (result.summary.skipped - interruptedRows.size).coerceAtLeast(0)

    if (isWideLayout) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        ImportStatTile("Created", result.summary.created, semantic.successBg, semantic.successText, Modifier.weight(1f))
        ImportStatTile("Updated", result.summary.updated, semantic.neutralBg, semantic.neutralText, Modifier.weight(1f))
        ImportStatTile("Skipped", skippedCount, semantic.warningBg, semantic.warningText, Modifier.weight(1f))
        ImportStatTile("Failed", result.summary.failed, semantic.dangerBg, semantic.dangerText, Modifier.weight(1f))
      }
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          ImportStatTile(
            "Created",
            result.summary.created,
            semantic.successBg,
            semantic.successText,
            Modifier.weight(1f),
          )
          ImportStatTile(
            "Updated",
            result.summary.updated,
            semantic.neutralBg,
            semantic.neutralText,
            Modifier.weight(1f),
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          ImportStatTile(
            "Skipped",
            skippedCount,
            semantic.warningBg,
            semantic.warningText,
            Modifier.weight(1f),
          )
          ImportStatTile("Failed", result.summary.failed, semantic.dangerBg, semantic.dangerText, Modifier.weight(1f))
        }
      }
    }

    if (interruptedRows.isNotEmpty()) {
      Card(
        colors = CardDefaults.cardColors(containerColor = semantic.neutralBg),
        border = BorderStroke(1.dp, semantic.neutralBorder),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("import_interrupted_attempt_slugs"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = "Already Imported (${interruptedRows.size})",
            style = MaterialTheme.typography.titleSmall,
            color = semantic.neutralText,
          )
          Text(
            text = "The interrupted attempt created these links before it stopped, so the retry found them on " +
              "the server. They are not counted as skipped.",
            style = MaterialTheme.typography.bodySmall,
            color = semantic.neutralText,
          )
          if (interruptedSlugs.isNotEmpty()) {
            val shown = interruptedSlugs.take(MAX_LISTED_SLUGS).joinToString(", ")
            val more = interruptedSlugs.size - MAX_LISTED_SLUGS
            Text(
              text = if (more > 0) "$shown …and $more more" else shown,
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
              color = semantic.neutralText,
            )
          }
        }
      }
    }

    if (existingSlugs.isNotEmpty() || dupBatchSlugs.isNotEmpty() || fallbackSkipped.isNotEmpty()) {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text("Skipped Slugs", style = MaterialTheme.typography.titleSmall)
          if (existingSlugs.isNotEmpty()) {
            Text(
              text = "Already exists (${existingSlugs.size}): ${existingSlugs.joinToString(", ")}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
            )
          }
          if (dupBatchSlugs.isNotEmpty()) {
            Text(
              text = "Duplicate in batch (${dupBatchSlugs.size}): ${dupBatchSlugs.joinToString(", ")}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
            )
          }
          if (fallbackSkipped.isNotEmpty()) {
            Text(
              text = "Skipped (${fallbackSkipped.size}): ${fallbackSkipped.joinToString(", ")}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
            )
          }
          val copyConfirmation = rememberCopyConfirmation()
          val allSkipped = (existingSlugs + dupBatchSlugs + fallbackSkipped).distinct()
          OutlinedButton(
            onClick = {
              scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Skipped slugs", allSkipped.joinToString(", "))))
                copyConfirmation.notifyCopied()
              }
            },
            modifier = Modifier
              .heightIn(min = 48.dp)
              .testTag("import_copy_skipped_slugs"),
          ) {
            CopyIcon(copyConfirmation.copied, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (copyConfirmation.copied) COPIED_LABEL else stringResource(R.string.import_copy_slugs))
          }
        }
      }
    }

    if (result.results.isNotEmpty()) {
      ImportResultsTable(rows = result.results)
    }

    if (result.errors.isNotEmpty()) {
      Card(
        colors = CardDefaults.cardColors(containerColor = semantic.dangerBg),
        border = BorderStroke(1.dp, semantic.dangerBorder),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = "Row Errors (${result.errors.size})",
            style = MaterialTheme.typography.titleSmall,
            color = semantic.dangerText,
          )
          result.errors.take(25).forEachIndexed { idx, err ->
            if (idx > 0) HorizontalDivider(color = semantic.dangerBorder.copy(alpha = 0.4f))
            val slugSuffix = err.slug?.takeIf { it.isNotBlank() }?.let { " · /$it" }.orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = "Row #${err.index + 1}$slugSuffix",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                color = semantic.dangerText,
              )
              Text(
                text = err.message,
                style = MaterialTheme.typography.bodySmall,
                color = semantic.dangerText,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ImportStatTile(label: String, count: Int, bg: Color, fg: Color, modifier: Modifier = Modifier) {
  Surface(
    modifier = modifier,
    color = bg,
    shape = MaterialTheme.shapes.medium,
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = count.toString(),
        style = MaterialTheme.typography.headlineSmall.copy(
          fontFamily = MonoFontFamily,
          fontWeight = FontWeight.Bold,
        ),
        color = fg,
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = fg,
        maxLines = 1,
      )
    }
  }
}

/** Every reported row with its final slug, including the client-assigned ones (§6.2 step 5). */
@Composable
private fun ImportResultsTable(rows: List<ImportRowResult>) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    shape = MaterialTheme.shapes.large,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("import_results_table"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text("Links (${rows.size})", style = MaterialTheme.typography.titleSmall)
      rows.take(MAX_RESULT_ROWS).forEach { row ->
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("import_result_row_${row.index}"),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = "#${row.index + 1}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = row.slug?.takeIf(String::isNotBlank)?.let { "/$it" } ?: "—",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
            modifier = Modifier.weight(1f),
          )
          Text(
            text = resultStatusLabel(row),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      if (rows.size > MAX_RESULT_ROWS) {
        Text(
          text = "…and ${rows.size - MAX_RESULT_ROWS} more",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

private fun resultStatusLabel(row: ImportRowResult): String = when {
  row.status == "skipped" && row.reason == ImportViewModel.INTERRUPTED_ATTEMPT_REASON ->
    "already imported (interrupted attempt)"

  row.status == "skipped" && row.reason == "slug_exists" -> "skipped (already exists)"

  row.status == "skipped" && row.reason == "duplicate_in_batch" -> "skipped (duplicate in batch)"

  else -> row.status
}

private const val MAX_RESULT_ROWS = 200
private const val MAX_LISTED_SLUGS = 25
