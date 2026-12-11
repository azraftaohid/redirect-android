package me.azraftaohid.redirect.testing

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

/**
 * Secret fields (blueprint §4.3): while a secret field is obfuscated, neither its semantics nor the platform
 * `AccessibilityNodeInfo` that accessibility services read may carry the typed [secret]. The node keeps its
 * password flag.
 */
fun SemanticsNodeInteraction.assertSecretMasked(secret: String) {
  val node = fetchSemanticsNode()
  val config = node.config
  assertTrue("the field is a password node", SemanticsProperties.Password in config)

  val editable = config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
  assertFalse("EditableText exposes the secret: $editable", secret in editable)
  assertTrue("EditableText keeps one mask character per typed character", editable.length == secret.length)
  val texts = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
  assertFalse("Text exposes the secret: $texts", texts.any { secret in it })

  val view = (node.root as ViewRootForTest).view
  val info = view.accessibilityNodeProvider?.createAccessibilityNodeInfo(node.id)
  assertNotNull("the Compose view builds an AccessibilityNodeInfo for the field", info)
  assertTrue("AccessibilityNodeInfo is a password node", info!!.isPassword)
  assertFalse("AccessibilityNodeInfo.text exposes the secret: ${info.text}", info.text?.contains(secret) == true)
}
