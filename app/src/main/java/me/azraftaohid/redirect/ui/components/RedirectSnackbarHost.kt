package me.azraftaohid.redirect.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.azraftaohid.redirect.ui.theme.LocalSemanticColors

/**
 * The app's only snackbar host: inverse Zinc colors, plus a hairline border in dark mode.
 *
 * It uses the slot overload of [Snackbar] because the `SnackbarData` one pads outside its surface, which would leave a
 * border floating around it. `SnackbarVisuals.withDismissAction` is not rendered; no caller sets it.
 */
@Composable
fun RedirectSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val borderColor = LocalSemanticColors.current.snackbarBorder
  val shape = SnackbarDefaults.shape

  SnackbarHost(hostState = hostState, modifier = modifier) { data ->
    Snackbar(
      modifier = Modifier
        .padding(12.dp)
        .then(if (borderColor.isSpecified) Modifier.border(1.dp, borderColor, shape) else Modifier)
        .testTag("app_snackbar"),
      action = data.visuals.actionLabel?.let { label ->
        {
          TextButton(
            onClick = data::performAction,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.inversePrimary),
            modifier = Modifier.heightIn(min = 48.dp),
          ) {
            Text(label)
          }
        }
      },
      shape = shape,
      containerColor = colors.inverseSurface,
      contentColor = colors.inverseOnSurface,
    ) {
      Text(data.visuals.message)
    }
  }
}
