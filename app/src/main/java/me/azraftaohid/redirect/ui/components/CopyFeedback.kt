package me.azraftaohid.redirect.ui.components

import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Label of a copy control while it confirms a copy. */
const val COPIED_LABEL = "Copied"

private const val COPY_CONFIRMATION_MILLIS = 1_800L

/**
 * Android 13+ shows its own clipboard preview after a copy, so a snackbar there would be a duplicate notification.
 * Older versions show nothing and need one.
 */
fun shouldShowCopySnackbar(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt <= Build.VERSION_CODES.S_V2

/** In-place confirmation of one copy control: [copied] stays true for a moment after the latest [notifyCopied]. */
@Stable
class CopyConfirmation internal constructor(private val scope: CoroutineScope, private val durationMillis: Long) {
  var copied by mutableStateOf(false)
    private set

  private var resetJob: Job? = null

  fun notifyCopied() {
    resetJob?.cancel()
    copied = true
    resetJob = scope.launch {
      delay(durationMillis)
      copied = false
    }
  }
}

@Composable
fun rememberCopyConfirmation(durationMillis: Long = COPY_CONFIRMATION_MILLIS): CopyConfirmation {
  val scope = rememberCoroutineScope()
  return remember(scope, durationMillis) { CopyConfirmation(scope, durationMillis) }
}

/**
 * Copy icon that turns into a check mark while [copied]. Pass a null [contentDescription] only when a text label
 * next to the icon names the action.
 */
@Composable
fun CopyIcon(
  copied: Boolean,
  contentDescription: String?,
  modifier: Modifier = Modifier,
  tint: Color = LocalContentColor.current,
) {
  Icon(
    imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
    contentDescription = if (copied && contentDescription != null) COPIED_LABEL else contentDescription,
    modifier = modifier,
    tint = tint,
  )
}
