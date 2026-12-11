package me.azraftaohid.redirect.platform

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle

/** The value of `ClipDescription.EXTRA_IS_SENSITIVE`, which the SDK only declares from API 33. */
private const val EXTRA_IS_SENSITIVE_LITERAL = "android.content.extra.IS_SENSITIVE"

/**
 * Plain-text [ClipData] marked sensitive (blueprint §4.3), so the system clipboard preview and keyboards hide it.
 * Use it for API tokens only; short links use a plain `ClipData`.
 */
fun sensitiveClipData(label: String, text: String): ClipData = ClipData.newPlainText(label, text).apply {
  val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    ClipDescription.EXTRA_IS_SENSITIVE
  } else {
    EXTRA_IS_SENSITIVE_LITERAL
  }
  description.extras = PersistableBundle().apply { putBoolean(key, true) }
}
