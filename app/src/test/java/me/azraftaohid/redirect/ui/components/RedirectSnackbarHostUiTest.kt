package me.azraftaohid.redirect.ui.components

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.azraftaohid.redirect.testing.SnackbarTestHost
import me.azraftaohid.redirect.testing.assertActionableNodesLabeled
import me.azraftaohid.redirect.ui.theme.RedirectTheme
import me.azraftaohid.redirect.ui.theme.Zinc300
import me.azraftaohid.redirect.ui.theme.Zinc50
import me.azraftaohid.redirect.ui.theme.Zinc700
import me.azraftaohid.redirect.ui.theme.Zinc800
import me.azraftaohid.redirect.ui.theme.Zinc900
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RedirectSnackbarHostUiTest {
  @get:Rule
  val composeRule = createComposeRule()

  private lateinit var colors: ColorScheme
  private var result: SnackbarResult? = null

  private fun showSnackbar(darkTheme: Boolean) {
    val hostState = SnackbarHostState()
    composeRule.setContent {
      RedirectTheme(darkTheme = darkTheme) {
        colors = MaterialTheme.colorScheme
        SnackbarTestHost(hostState) {
          LaunchedEffect(Unit) {
            result = hostState.showSnackbar("Copied link", actionLabel = "QR", duration = SnackbarDuration.Indefinite)
          }
        }
      }
    }
    composeRule.waitForIdle()
  }

  /** The surface's color at its top edge, then a few pixels inside it. */
  private fun edgeAndFill() = composeRule.onNodeWithTag("app_snackbar").captureToImage().toPixelMap().let {
    it[it.width / 2, 0] to it[it.width / 2, 4]
  }

  @Test
  fun darkSnackbar_isZinc800WithABorderOnItsSurfaceEdge() {
    showSnackbar(darkTheme = true)
    assertEquals(
      listOf(Zinc800, Zinc50, Zinc300),
      colors.run {
        listOf(inverseSurface, inverseOnSurface, inversePrimary)
      },
    )
    assertEquals(Zinc700 to Zinc800, edgeAndFill())
  }

  @Test
  fun lightSnackbar_isZinc900WithoutABorder() {
    showSnackbar(darkTheme = false)
    assertEquals(
      listOf(Zinc900, Zinc50, Zinc300),
      colors.run {
        listOf(inverseSurface, inverseOnSurface, inversePrimary)
      },
    )
    assertEquals(Zinc900 to Zinc900, edgeAndFill())
  }

  @Test
  fun action_isLabeledAndReportsItsResult() {
    showSnackbar(darkTheme = true)
    composeRule.assertActionableNodesLabeled()
    composeRule.onNodeWithText("QR").performClick()
    composeRule.waitForIdle()
    assertEquals(SnackbarResult.ActionPerformed, result)
  }
}
