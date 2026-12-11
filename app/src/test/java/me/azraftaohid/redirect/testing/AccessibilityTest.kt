package me.azraftaohid.redirect.testing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The accessibility gate must catch unlabeled controls, or a passing screen test proves nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AccessibilityTest {
  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun unlabeledClickableAndSwitch_areReported() {
    composeRule.setContent {
      Column {
        Box(Modifier.size(20.dp).clickable {}.testTag("bare_clickable"))
        Switch(checked = true, onCheckedChange = {}, modifier = Modifier.testTag("bare_switch"))
      }
    }
    val error = assertThrows(AssertionError::class.java) { composeRule.assertActionableNodesLabeled() }
    assertTrue(error.message!!, "bare_clickable: no label" in error.message!!)
    assertTrue(error.message!!, "bare_switch: no label" in error.message!!)
  }

  @Test
  fun textOrContentDescription_labelsAControl_andDisabledControlsAreSkipped() {
    composeRule.setContent {
      Column {
        Box(Modifier.clickable {}) { Text("Labeled by text") }
        Box(Modifier.size(20.dp).semantics { contentDescription = "Labeled" }.clickable {})
        Box(Modifier.size(20.dp).clickable(enabled = false) {})
      }
    }
    composeRule.assertActionableNodesLabeled()
  }
}
