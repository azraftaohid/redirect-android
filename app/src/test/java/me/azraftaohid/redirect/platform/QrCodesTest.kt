package me.azraftaohid.redirect.platform

import android.content.Context
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrCodesTest {
  @Test
  fun generatesBitmapAtRequestedResolution() {
    val bmp = QrCodes.generateQrBitmap("https://go.example.com/abc", sizePx = 256)
    assertEquals(256, bmp.width)
    assertEquals(256, bmp.height)
    assertTrue(bmp.byteCount > 0)
  }

  @Test
  fun concurrentShareWrites_leaveOneValidPng_andNoTempFiles() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val results = runBlocking(Dispatchers.Default) {
      (1..6).map { async { QrCodes.writeShareablePng(context, "abc", "https://go.example.com/abc") } }.awaitAll()
    }

    results.forEach { assertTrue("every write succeeds: $it", it.isSuccess) }
    val dir = File(context.cacheDir, "qr")
    assertEquals(listOf("redirect-abc.png"), dir.list()!!.sorted())
    val file = File(dir, "redirect-abc.png")
    val bytes = file.readBytes()
    assertTrue(bytes.size > PNG_SIGNATURE.size)
    assertArrayEquals(PNG_SIGNATURE, bytes.copyOf(PNG_SIGNATURE.size))
    val decoded = BitmapFactory.decodeFile(file.path)
    assertNotNull("the PNG decodes", decoded)
    assertEquals(1024, decoded.width)
  }

  private companion object {
    val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
  }
}
