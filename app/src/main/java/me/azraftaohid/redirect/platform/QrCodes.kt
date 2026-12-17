package me.azraftaohid.redirect.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** ZXing QR bitmaps plus the PNG save and share helpers. The helpers catch only `IOException`/`SecurityException`. */
object QrCodes {
  private const val EXPORT_SIZE_PX = 1024

  fun generateQrBitmap(content: String, sizePx: Int = EXPORT_SIZE_PX): Bitmap {
    val hints = mapOf(
      EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
      EncodeHintType.MARGIN to 2,
      EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val width = matrix.width
    val height = matrix.height
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
      val rowOffset = y * width
      for (x in 0 until width) {
        pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
      }
    }
    return createBitmap(width, height).apply {
      setPixels(pixels, 0, width, 0, 0, width, height)
    }
  }

  /** Writes a high-resolution QR PNG for [content] to the document at [uri] (from `CreateDocument`). */
  suspend fun savePng(context: Context, uri: Uri, content: String): Result<Unit> = io {
    val bitmap = generateQrBitmap(content)
    try {
      val stream = context.contentResolver.openOutputStream(uri, "wt")
        ?: throw IOException("Could not open the destination file.")
      stream.use { out ->
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException("Could not encode the QR image.")
      }
    } finally {
      bitmap.recycle()
    }
  }

  /**
   * Writes a high-resolution QR PNG for [content] to the app cache and returns a shareable FileProvider URI. The PNG
   * is written to a unique temp file and renamed into place, so concurrent calls never interleave their bytes.
   */
  suspend fun writeShareablePng(context: Context, slug: String, content: String): Result<Uri> = io {
    val dir = File(context.cacheDir, "qr").apply { mkdirs() }
    val safeSlug = slug.replace(Regex("[^A-Za-z0-9_-]"), "_")
    val file = File(dir, "redirect-$safeSlug.png")
    val temp = File.createTempFile("redirect-$safeSlug-", ".tmp", dir)
    var moved = false
    try {
      val bitmap = generateQrBitmap(content)
      try {
        FileOutputStream(temp).use { out ->
          if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
            throw IOException("Could not encode the QR image.")
          }
        }
      } finally {
        bitmap.recycle()
      }
      // rename() replaces the target atomically; delete-then-rename covers file systems that refuse to replace.
      moved = temp.renameTo(file) || (file.delete() && temp.renameTo(file))
      if (!moved) throw IOException("Could not store the QR image.")
    } finally {
      if (!moved) temp.delete()
    }
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
  }

  private suspend fun <T> io(block: () -> T): Result<T> = withContext(Dispatchers.IO) {
    try {
      Result.success(block())
    } catch (e: IOException) {
      Result.failure(e)
    } catch (e: SecurityException) {
      Result.failure(e)
    }
  }
}
