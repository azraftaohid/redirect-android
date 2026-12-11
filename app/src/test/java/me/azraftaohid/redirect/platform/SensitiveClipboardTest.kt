package me.azraftaohid.redirect.platform

import android.content.ClipDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SensitiveClipboardTest {
  @Test
  fun sensitiveClipData_isPlainTextMarkedSensitive() {
    val clip = sensitiveClipData("API token", "tok-secret")

    assertEquals("API token", clip.description.label)
    assertTrue(clip.description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN))
    assertEquals("tok-secret", clip.getItemAt(0).text)
    assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    // The API 28–32 literal is the same key, so older Androids honour it as well.
    assertEquals("android.content.extra.IS_SENSITIVE", ClipDescription.EXTRA_IS_SENSITIVE)
  }
}
