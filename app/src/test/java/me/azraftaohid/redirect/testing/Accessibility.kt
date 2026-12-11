package me.azraftaohid.redirect.testing

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.isRoot
import org.junit.Assert.assertTrue

/**
 * Accessibility gate (blueprint §7.3, D17): fails on any enabled node that can be clicked or toggled but has neither a
 * content description nor text, so TalkBack would announce it without a subject. It walks the merged tree of every
 * root, so dialogs and bottom sheets are checked too. Call it after `setContent` in each screen's test.
 */
fun SemanticsNodeInteractionsProvider.assertActionableNodesLabeled() {
  val problems = mutableListOf<String>()
  onAllNodes(isRoot()).fetchSemanticsNodes().forEach { collectUnlabeled(it, problems) }
  assertTrue("unlabeled actionable nodes:\n${problems.joinToString("\n")}", problems.isEmpty())
}

private fun collectUnlabeled(node: SemanticsNode, problems: MutableList<String>) {
  val config = node.config
  val actionable = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config
  val enabled = SemanticsProperties.Disabled !in config
  val labeled = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.isNotBlank() } ||
    config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.isNotBlank() }
  if (actionable && enabled && !labeled) {
    problems += "${config.getOrNull(SemanticsProperties.TestTag) ?: "node #${node.id}"}: no label"
  }
  node.children.forEach { collectUnlabeled(it, problems) }
}
