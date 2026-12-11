package me.azraftaohid.redirect.ui.components

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString

/**
 * Secure text fields mask only the drawn glyphs: their semantics, and so the text that accessibility services read,
 * still carry the plain secret. While [masked], this replaces that text with one bullet per character, as
 * `PasswordVisualTransformation` used to. Pass it as the field's own `modifier` so it overrides the field's value.
 */
fun Modifier.maskSecretSemantics(state: TextFieldState, masked: Boolean = true): Modifier = if (masked) {
  semantics { editableText = AnnotatedString(SECRET_MASK.toString().repeat(state.text.length)) }
} else {
  this
}

private const val SECRET_MASK = '•'
