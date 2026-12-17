package me.azraftaohid.redirect.platform

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.IntentFilter
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.os.BundleCompat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContentResolverDocumentStoreTest {
  private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
  private val resolver = context.contentResolver
  private val store = ContentResolverDocumentStore(context)
  private val uri = Uri.parse("content://$AUTHORITY/doc")

  /** A document URI, as `CreateDocument` returns: `delete` and staged writes target these. */
  private val docUri = DocumentsContract.buildDocumentUri(AUTHORITY, "links.json")

  private fun stagedFiles(): List<File> = File(context.cacheDir, "export").listFiles()?.toList().orEmpty()

  @Before
  fun setUp() {
    DocProvider.columns = SizeColumn.Declared(0L)
    DocProvider.queryFailure = null
    DocProvider.flags = DocumentsContract.Document.FLAG_SUPPORTS_DELETE
    DocProvider.calls.clear()
    Robolectric.buildContentProvider(DocProvider::class.java).create(AUTHORITY)
    // Registered as a documents provider, so DocumentsContract.isDocumentUri accepts its URIs.
    val component = ComponentName(context, DocProvider::class.java)
    shadowOf(context.packageManager).apply {
      addOrUpdateProvider(addProviderIfNotPresent(component).apply { authority = AUTHORITY })
      addIntentFilterForProvider(component, IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
    }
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
  fun stagedCommit_roundTripsUtf8_inChunks_andLeavesNoStagedFile() {
    val text = "héllo · 🔗 ünïcode\n".repeat(5_000) // many copy chunks
    val bytes = text.toByteArray(Charsets.UTF_8)
    val sink = ByteArrayOutputStream()
    shadowOf(resolver).registerOutputStream(docUri, sink)

    runBlocking {
      val staged = store.openStagedWriter(docUri.toString()).getOrThrow()
      assertEquals(1, stagedFiles().size)
      staged.writer.write(text)
      assertEquals("nothing reaches the document before commit", 0, sink.size())
      assertTrue(staged.commit().isSuccess)
      assertTrue("abort after a commit keeps the document", staged.abort().isSuccess)
    }

    assertTrue(sink.toByteArray().contentEquals(bytes))
    assertTrue(stagedFiles().isEmpty())
    assertTrue(DocProvider.calls.isEmpty())

    DocProvider.columns = SizeColumn.Declared(bytes.size.toLong())
    shadowOf(resolver).registerInputStream(docUri, ByteArrayInputStream(sink.toByteArray()))
    assertEquals(text, runBlocking { store.readText(docUri.toString(), maxBytes = 1024 * 1024) }.getOrThrow())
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
  fun stagedAbort_discardsTheStagedFile_andDeletesTheDocument() {
    val sink = ByteArrayOutputStream()
    shadowOf(resolver).registerOutputStream(docUri, sink)

    runBlocking {
      val staged = store.openStagedWriter(docUri.toString()).getOrThrow()
      staged.writer.write("partial")
      assertTrue(staged.abort().isSuccess)
      assertTrue("a second abort does nothing", staged.abort().isSuccess)
      assertTrue("commit after abort fails", staged.commit().isFailure)
    }

    assertEquals(0, sink.size())
    assertTrue(stagedFiles().isEmpty())
    assertEquals(listOf(DELETE_DOCUMENT to docUri), DocProvider.calls)
  }

  @Test
  fun stagedCommit_copyFailure_discardsTheStagedFile_andDeletesTheDocument() {
    shadowOf(resolver).registerOutputStream(docUri, FailingOutputStream(IOException("disk full")))

    val result = runBlocking {
      val staged = store.openStagedWriter(docUri.toString()).getOrThrow()
      staged.writer.write("x")
      staged.commit().also { assertTrue("abort after a failed commit does nothing", staged.abort().isSuccess) }
    }

    assertEquals("disk full", result.exceptionOrNull()?.message)
    assertTrue(stagedFiles().isEmpty())
    assertEquals(listOf(DELETE_DOCUMENT to docUri), DocProvider.calls)
  }

  @Test
  fun stagedCommit_securityException_isAFailedResult() {
    shadowOf(resolver).registerOutputStreamSupplier(docUri) { throw SecurityException("permission revoked") }

    val result = runBlocking {
      val staged = store.openStagedWriter(docUri.toString()).getOrThrow()
      staged.commit()
    }

    assertTrue(result.exceptionOrNull() is SecurityException)
    assertTrue(stagedFiles().isEmpty())
  }

  @Test
  fun stagedCommit_cancelledMidCopy_discardsTheStagedFile_andDeletesTheDocument() {
    lateinit var job: Job
    shadowOf(resolver).registerOutputStream(
      docUri,
      object : OutputStream() {
        override fun write(b: Int) = job.cancel()

        override fun write(b: ByteArray, off: Int, len: Int) = job.cancel()
      },
    )

    runBlocking {
      val staged = store.openStagedWriter(docUri.toString()).getOrThrow()
      staged.writer.write("x".repeat(3 * DEFAULT_BUFFER_SIZE))
      job = launch(start = CoroutineStart.LAZY) { staged.commit() }
      job.join()
    }

    assertTrue(job.isCancelled)
    assertTrue(stagedFiles().isEmpty())
    assertEquals(listOf(DELETE_DOCUMENT to docUri), DocProvider.calls)
  }

  @Test
  fun openStagedWriter_removesFilesLeftByADeadProcess_butKeepsLiveOnes() {
    val leftover = File(context.cacheDir, "export").apply { mkdirs() }.resolve("export-left.json")
    leftover.writeText("partial")

    runBlocking {
      val first = store.openStagedWriter(docUri.toString()).getOrThrow()
      assertFalse(leftover.exists())
      val second = store.openStagedWriter(docUri.toString()).getOrThrow()
      assertEquals(2, stagedFiles().size)
      first.abort()
      second.abort()
    }
    assertTrue(stagedFiles().isEmpty())
  }

  @Test
  fun delete_asksTheDocumentsProvider() {
    assertEquals(true, runBlocking { store.delete(docUri.toString()) }.getOrThrow())
    assertEquals(listOf(DELETE_DOCUMENT to docUri), DocProvider.calls)
  }

  @Test
  fun delete_isFalseWithoutAsking_whenTheProviderCannotDelete() {
    DocProvider.flags = 0
    assertEquals(false, runBlocking { store.delete(docUri.toString()) }.getOrThrow())

    DocProvider.flags = null
    assertEquals(false, runBlocking { store.delete(docUri.toString()) }.getOrThrow())

    assertTrue(DocProvider.calls.isEmpty())
  }

  @Test
  fun delete_isFalseWithoutAsking_forAUriThatIsNotADocument() {
    assertEquals(false, runBlocking { store.delete(uri.toString()) }.getOrThrow())
    assertTrue(DocProvider.calls.isEmpty())
  }

  @Test
  fun delete_securityException_isAFailedResult() {
    DocProvider.queryFailure = SecurityException("permission revoked")
    assertTrue(runBlocking { store.delete(docUri.toString()) }.exceptionOrNull() is SecurityException)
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
      val names = mutableListOf(OpenableColumns.DISPLAY_NAME)
      val values = mutableListOf<Any?>("links.json")
      when (val c = columns) {
        is SizeColumn.Declared -> {
          names += OpenableColumns.SIZE
          values += c.bytes
        }

        SizeColumn.Null -> {
          names += OpenableColumns.SIZE
          values += null
        }

        SizeColumn.Omitted -> Unit
      }
      flags?.let {
        names += DocumentsContract.Document.COLUMN_FLAGS
        values += it
      }
      return MatrixCursor(names.toTypedArray()).apply { addRow(values.toTypedArray()) }
    }

    /** `DocumentsContract.deleteDocument` arrives here, with the document URI in its extras. */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
      calls += method to extras?.let { BundleCompat.getParcelable(it, "uri", Uri::class.java) }
      return null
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

      /** The document's `COLUMN_FLAGS`; `null` omits the column. */
      @Volatile
      var flags: Int? = null

      /** Every provider `call`, as (method, document URI). */
      val calls: MutableList<Pair<String, Uri?>> = Collections.synchronizedList(mutableListOf())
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
    const val DELETE_DOCUMENT = "android:deleteDocument"
  }
}
