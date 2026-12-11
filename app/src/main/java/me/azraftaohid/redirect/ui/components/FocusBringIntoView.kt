package me.azraftaohid.redirect.ui.components

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged

/**
 * Keeps the focused text field visible when the on-screen keyboard shrinks a scrollable form. Optionally an anchor
 * (usually the submit button) is brought into view first, so the field and the anchor both stay on screen.
 *
 * Use [rememberFocusBringIntoViewState], then [focusBringIntoViewport] on the scrollable container,
 * [bringIntoViewOnFocus] on each field, and [focusBringIntoViewAnchor] on the anchor.
 */
@Stable
class FocusBringIntoViewState<K : Any> internal constructor() {
  internal var focused: K? by mutableStateOf(null)
  internal var viewportHeightPx: Int by mutableIntStateOf(0)
  internal val anchor = BringIntoViewRequester()
  private val requesters = HashMap<K, BringIntoViewRequester>()

  internal fun requester(key: K): BringIntoViewRequester = requesters.getOrPut(key) { BringIntoViewRequester() }
}

/**
 * [revealAnchorFor] decides, per focused field, whether the anchor is brought into view too. A change of
 * [refreshKey] (for example an expanding section) re-runs the scroll for the field that has focus.
 */
@Composable
fun <K : Any> rememberFocusBringIntoViewState(
  revealAnchorFor: (K) -> Boolean = { false },
  refreshKey: Any? = null,
): FocusBringIntoViewState<K> {
  val state = remember { FocusBringIntoViewState<K>() }
  val currentRevealAnchorFor by rememberUpdatedState(revealAnchorFor)
  LaunchedEffect(state.focused, state.viewportHeightPx, refreshKey) {
    val active = state.focused ?: return@LaunchedEffect
    if (state.viewportHeightPx <= 0) return@LaunchedEffect
    // Two frames: the resized viewport is laid out before scrolling.
    withFrameNanos { }
    withFrameNanos { }
    if (currentRevealAnchorFor(active)) state.anchor.bringIntoView()
    state.requester(active).bringIntoView()
  }
  return state
}

/** On the scrollable container: tracks its height, which changes when the keyboard opens or closes. */
fun Modifier.focusBringIntoViewport(state: FocusBringIntoViewState<*>): Modifier =
  onSizeChanged { state.viewportHeightPx = it.height }

/** On a text field: brings it into view while it has focus. */
fun <K : Any> Modifier.bringIntoViewOnFocus(state: FocusBringIntoViewState<K>, key: K): Modifier =
  bringIntoViewRequester(state.requester(key)).onFocusChanged {
    if (it.hasFocus) {
      state.focused = key
    } else if (state.focused == key) {
      state.focused = null
    }
  }

/** On the anchor that [rememberFocusBringIntoViewState]'s `revealAnchorFor` keeps visible. */
fun Modifier.focusBringIntoViewAnchor(state: FocusBringIntoViewState<*>): Modifier =
  bringIntoViewRequester(state.anchor)
