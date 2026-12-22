package me.azraftaohid.redirect.ui.components

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyFeedbackTest {
  @Test
  fun copySnackbar_isOnlyForVersionsWithoutTheClipboardPreview() {
    assertTrue(shouldShowCopySnackbar(28))
    assertTrue(shouldShowCopySnackbar(32))
    assertFalse(shouldShowCopySnackbar(33))
    assertFalse(shouldShowCopySnackbar(36))
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun reTapping_restartsTheConfirmation() = runTest {
    val confirmation = CopyConfirmation(backgroundScope, durationMillis = 1_800)
    assertFalse(confirmation.copied)

    confirmation.notifyCopied()
    advanceTimeBy(1_000)
    confirmation.notifyCopied()
    advanceTimeBy(1_700)
    assertTrue("the first tap's timer must not end the second confirmation", confirmation.copied)

    advanceTimeBy(100)
    runCurrent()
    assertFalse(confirmation.copied)
  }
}
