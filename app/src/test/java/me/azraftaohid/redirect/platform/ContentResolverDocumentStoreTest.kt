package me.azraftaohid.redirect.platform

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContentResolverDocumentStoreTest {
  private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
  private val resolver = context.contentResolver
  private val store = ContentResolverDocumentStore(context)
  private val uri = Uri.parse("content://$AUTHORITY/doc")

  @Before
  fun setUp() {
    DocProvider.columns = SizeColumn.Declared(0L)
    DocProvider.queryFailure = null
    Robolectric.buildContentProvider(DocProvider::class.java).create(AUTHORITY)
  }

  @Test
  fun readText_rejectsByDeclaredSize_withoutOpeningTheStream() {
    DocProvider.columns = SizeColumn.Declared(11L)
    var opened = false
    shadowOf(resolver).registerInputStreamSupplier(uri) {
      opened = true
      ByteArrayInputStream(ByteArray(11))
    }

    val result = runBlocking { store.readText(uri.toString(), maxBytes = 10) }

    assertTrue(result.exceptionOrNull() is IOException)
    assertFalse("the declared size must reject before reading", opened)
  }

  @Test
  fun readText_boundedReadIsTheBackstop_whenSizeIsNull() {
    DocProvider.columns = SizeColumn.Null
    shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream(ByteArray(11)))

    val result = runBlocking { store.readText(uri.toString(), maxBytes = 10) }

    assertTrue(result.exceptionOrNull() is IOException)
  }

  @Test
  fun readText_boundedReadIsTheBackstop_whenSizeIsOmitted() {
    DocProvider.columns = SizeColumn.Omitted
    shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream(ByteArray(11)))

    val result = runBlocking { store.readText(uri.toString(), maxBytes = 10) }

    assertTrue(result.exceptionOrNull() is IOException)
  }

  @Test
  fun readText_atTheLimit_succeeds_whenSizeIsOmitted() {
    DocProvider.columns = SizeColumn.Omitted
    shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream("0123456789".toByteArray()))

    val result = runBlocking { store.readText(uri.toString(), maxBytes = 10) }

    assertEquals("0123456789", result.getOrThrow())
  }

  @Test
  fun writeThenRead_roundTripsUtf8() {
    val text = "héllo · 🔗 ünïcode"
    val bytes = text.toByteArray(Charsets.UTF_8)
    val sink = ByteArrayOutputStream()
    shadowOf(resolver).registerOutputStream(uri, sink)

    assertTrue(runBlocking { store.writeText(uri.toString(), text) }.isSuccess)
    assertTrue(sink.toByteArray().contentEquals(bytes))

    DocProvider.columns = SizeColumn.Declared(bytes.size.toLong())
    shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream(sink.toByteArray()))
    assertEquals(text, runBlocking { store.readText(uri.toString(), maxBytes = 1024) }.getOrThrow())
  }

  @Test
  fun readText_ioException_isAFailedResult() {
    shadowOf(resolver).registerInputStream(uri, FailingInputStream(IOException("provider died")))

    val result = runBlocking { store.readText(uri.toString(), maxBytes = 1024) }

    assertEquals("provider died", result.exceptionOrNull()?.message)
    assertTrue(result.exceptionOrNull() is IOException)
  }

  @Test
  fun readText_securityException_isAFailedResult() {
    DocProvider.queryFailure = SecurityException("permission revoked")

    val result = runBlocking { store.readText(uri.toString(), maxBytes = 1024) }

    assertTrue(result.exceptionOrNull() is SecurityException)
  }

  @Test
  fun writeText_ioAndSecurityExceptions_areFailedResults() {
    shadowOf(resolver).registerOutputStream(uri, FailingOutputStream(IOException("disk full")))
    val io = runBlocking { store.writeText(uri.toString(), "x") }
    assertTrue(io.exceptionOrNull() is IOException)

    shadowOf(resolver).registerOutputStreamSupplier(uri) { throw SecurityException("permission revoked") }
    val security = runBlocking { store.writeText(uri.toString(), "x") }
    assertTrue(security.exceptionOrNull() is SecurityException)
  }

  @Test
  fun displayName_readsTheOpenableColumn() {
    DocProvider.columns = SizeColumn.Declared(1L)
    assertEquals("links.json", runBlocking { store.displayName(uri.toString()) }.getOrThrow())
  }

  sealed interface SizeColumn {
    data class Declared(val bytes: Long) : SizeColumn

    data object Null : SizeColumn

    data object Omitted : SizeColumn
  }

  class DocProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?,
    ): Cursor {
      queryFailure?.let { throw it }
      return when (val c = columns) {
        is SizeColumn.Declared -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
          .apply { addRow(arrayOf<Any?>("links.json", c.bytes)) }

        SizeColumn.Null -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
          .apply { addRow(arrayOf<Any?>("links.json", null)) }

        SizeColumn.Omitted -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME))
          .apply { addRow(arrayOf<Any?>("links.json")) }
      }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
      0

    companion object {
      @Volatile
      var columns: SizeColumn = SizeColumn.Declared(0L)

      @Volatile
      var queryFailure: RuntimeException? = null
    }
  }

  private class FailingInputStream(private val failure: IOException) : InputStream() {
    override fun read(): Int = throw failure

    override fun read(b: ByteArray, off: Int, len: Int): Int = throw failure
  }

  private class FailingOutputStream(private val failure: IOException) : OutputStream() {
    override fun write(b: Int) = throw failure

    override fun write(b: ByteArray, off: Int, len: Int) = throw failure
  }

  private companion object {
    const val AUTHORITY = "me.azraftaohid.redirect.test.docs"
  }
}
