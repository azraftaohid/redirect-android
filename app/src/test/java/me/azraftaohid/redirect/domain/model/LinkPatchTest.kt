package me.azraftaohid.redirect.domain.model

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPatchTest {
  @Test
  fun linkPatch_serializesOnlyChangedFieldsAndPreservesExplicitNull() {
    val patch = LinkPatch(
      title = null,
      hasTitle = true,
      expiresAt = null,
      hasExpiresAt = true,
      isActive = false,
      hasIsActive = true,
    )
    val obj = patch.toJsonObject()
    assertEquals(3, obj.size)
    assertTrue(obj["title"] is JsonNull)
    assertTrue(obj["expiresAt"] is JsonNull)
    assertEquals("false", obj["isActive"]?.jsonPrimitive?.content)
    assertFalse("slug" in obj)
  }
}
