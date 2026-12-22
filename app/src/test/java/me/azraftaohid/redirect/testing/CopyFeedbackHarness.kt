package me.azraftaohid.redirect.testing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import me.azraftaohid.redirect.ui.components.RedirectSnackbarHost
import org.junit.Assert.assertNull
import org.robolectric.shadows.ShadowToast

/** Shows the app's snackbar host over [content], as the root `Scaffold` does. */
@Composable
fun SnackbarTestHost(hostState: SnackbarHostState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  Box(modifier = modifier.fillMaxSize()) {
    content()
    RedirectSnackbarHost(hostState = hostState, modifier = Modifier.align(Alignment.BottomCenter))
  }
}

fun clipboardManager(): ClipboardManager =
  ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)

fun primaryClip(): ClipData = clipboardManager().primaryClip!!

fun ComposeTestRule.assertNoSnackbarOrToast() {
  waitForIdle()
  onNodeWithTag("app_snackbar").assertDoesNotExist()
  assertNoToast()
}

fun ComposeTestRule.assertSnackbarWithoutToast(message: String) {
  waitUntil(5_000) { onAllNodesWithTag("app_snackbar").fetchSemanticsNodes().isNotEmpty() }
  waitForIdle()
  onNodeWithText(message).assertIsDisplayed()
  assertNoToast()
}

fun assertNoToast() = assertNull("no Toast for a clipboard copy", ShadowToast.getLatestToast())
