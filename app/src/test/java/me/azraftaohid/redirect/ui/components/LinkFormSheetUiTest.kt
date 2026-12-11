package me.azraftaohid.redirect.ui.components

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import me.azraftaohid.redirect.domain.model.LinkRecord
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.sampleLink
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkFormSheetUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private fun setSheet(existing: LinkRecord?) {
    composeRule.setContent {
      RedirectTheme {
        LinkFormSheet(
          existingLink = existing,
          serverBaseUrl = "https://go.example.com",
          isSubmitting = false,
          serverError = null,
          onDismiss = {},
          onCreate = {},
          onPatch = { _, _ -> },
        )
      }
    }
    composeRule.waitForIdle()
  }

  private fun toggleIs(state: ToggleableState) =
    SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, state)

  @Test
  fun everyActionableNodeIsLabeled_create() {
    setSheet(existing = null)
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun everyActionableNodeIsLabeled_edit() {
    setSheet(existing = sampleLink())
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun switches_areOneLabeledToggleEach() {
    setSheet(existing = null)
    for (tag in listOf("form_active_switch", "form_forward_query_switch")) {
      composeRule.onNodeWithTag(tag)
        .performScrollTo()
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        .assert(toggleIs(ToggleableState.On))
        .performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag(tag).assert(toggleIs(ToggleableState.Off))
    }
  }
}
