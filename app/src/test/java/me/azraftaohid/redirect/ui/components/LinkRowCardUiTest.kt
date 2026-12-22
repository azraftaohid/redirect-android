package me.azraftaohid.redirect.ui.components

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import me.azraftaohid.redirect.domain.model.LinkRecord
import me.azraftaohid.redirect.testing.LONG_SLUG
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.testing.assertDisplaysSlug
import me.azraftaohid.redirect.testing.assertWrapsWithoutOrphanedSlash
import me.azraftaohid.redirect.testing.sampleLink
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkRowCardUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private var statsClicks = 0
  private var copyClicks = 0
  private val toggles = mutableListOf<Boolean>()
  private val tagClicks = mutableListOf<String>()

  private fun setCard(link: LinkRecord = sampleLink()) {
    composeRule.setContent {
      RedirectTheme {
        LinkRowCard(
          link = link,
          isToggling = false,
          onCopyShortUrl = { copyClicks++ },
          onToggleActive = { toggles += it },
          onTagClick = { tagClicks += it },
          onViewStats = { statsClicks++ },
          onShowQr = {},
          onEdit = {},
          onDelete = {},
        )
      }
    }
    composeRule.waitForIdle()
  }

  @Test
  fun everyActionableNodeIsLabeled() {
    setCard()
    composeRule.assertActionableNodesLabeled()
  }

  @Test
  fun activeSwitch_isOneToggleLabeledByItsStatus() {
    setCard()
    composeRule.onNodeWithTag("link_toggle_imported-xxal")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
      .assert(
        SemanticsMatcher("labeled Active") { node ->
          node.config[SemanticsProperties.Text].any {
            it.text ==
              "Active"
          }
        },
      )
      .performClick()
    assertEquals(listOf(false), toggles)
  }

  @Test
  fun expiredLink_switchIsDisabled() {
    setCard(sampleLink(expiresAt = "2020-01-01T00:00:00.000Z"))
    composeRule.onNodeWithTag("link_toggle_imported-xxal").assertIsNotEnabled()
  }

  @Test
  fun tagChip_isAButtonThatFiltersByTag() {
    setCard()
    composeRule.onNodeWithTag("tag_chip_imported-xxal_docs")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
      .assert(SemanticsMatcher("onClickLabel") { it.config[SemanticsActions.OnClick].label == "Filter by tag" })
      .performClick()
    assertEquals(listOf("docs"), tagClicks)
  }

  @Test
  fun clickingSlugOrCardOpensStats_whileCopyDoesNot() {
    setCard()
    composeRule.onNodeWithTag("link_slug_imported-xxal", useUnmergedTree = true).assertIsDisplayed()

    composeRule.onNodeWithTag("copy_slug_imported-xxal").performClick()
    composeRule.waitForIdle()
    assertEquals(1, copyClicks)
    assertEquals(0, statsClicks)

    composeRule.onNodeWithTag("link_card_imported-xxal").performClick()
    composeRule.waitForIdle()
    assertEquals(1, statsClicks)
  }

  @Test
  fun copyButton_confirmsInPlace_thenReverts() {
    setCard()
    val copy = composeRule.onNodeWithTag("copy_slug_imported-xxal")
    copy.assertContentDescriptionEquals("Copy short URL").performClick()
    composeRule.waitForIdle()
    copy.assertContentDescriptionEquals("Copied")
    composeRule.assertActionableNodesLabeled()

    composeRule.mainClock.advanceTimeBy(2_000)
    composeRule.waitForIdle()
    copy.assertContentDescriptionEquals("Copy short URL")
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun longSlug_keepsTheSlashOnItsLine_andAnnouncesACleanSlug() {
    setCard(sampleLink(slug = LONG_SLUG))
    composeRule.onNodeWithTag("link_slug_$LONG_SLUG", useUnmergedTree = true)
      .assertDisplaysSlug(LONG_SLUG)
      .assertWrapsWithoutOrphanedSlash()
    composeRule.assertActionableNodesLabeled()

    composeRule.onNodeWithTag("link_card_$LONG_SLUG").performClick()
    composeRule.waitForIdle()
    assertEquals(1, statsClicks)
  }
}
