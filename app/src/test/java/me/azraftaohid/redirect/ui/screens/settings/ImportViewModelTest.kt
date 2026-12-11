package me.azraftaohid.redirect.ui.screens.settings

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.FakeCredentialStore
import me.azraftaohid.redirect.domain.importer.FieldMappingMode
import me.azraftaohid.redirect.domain.importer.ImportTargetField
import me.azraftaohid.redirect.domain.importer.SlashDateOrder
import me.azraftaohid.redirect.domain.importer.ValidTransformedImportItem
import me.azraftaohid.redirect.domain.model.ImportConflictMode
import me.azraftaohid.redirect.domain.model.ImportInterruptedException
import me.azraftaohid.redirect.domain.model.ImportLinkInput
import me.azraftaohid.redirect.domain.model.ServerConfig
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.testing.FakeDocumentStore
import me.azraftaohid.redirect.testing.FakeHttp
import me.azraftaohid.redirect.testing.MainDispatcherRule
import me.azraftaohid.redirect.testing.Recorded
import me.azraftaohid.redirect.testing.Reply
import me.azraftaohid.redirect.testing.awaitCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ImportViewModelTest {
  /** Queued main dispatcher: work only runs when the test advances it, which makes off-main work observable. */
  @get:Rule
  val main = MainDispatcherRule(StandardTestDispatcher())

  private val http = FakeHttp()
  private val docs = FakeDocumentStore()
  private val stale = ServerConfig(baseUrl = "https://go.example.com", apiToken = "tok-1", tokenSetAtMillis = 1L)

  private val scheduler get() = main.dispatcher.scheduler

  /** Stands in for `Dispatchers.Default`, on its own scheduler: a transform runs only when the test lets it. */
  private val compute = StandardTestDispatcher()

  private fun importViewModel(repo: RedirectRepository) = ImportViewModel(repo, docs, transformDispatcher = compute)

  private fun signedInRepository(): RedirectRepository {
    http.handler = { FakeHttp.principal() }
    val repo = RedirectRepository(FakeCredentialStore(stale), http.apiClient())
    runBlocking { repo.ensureBootstrapped() }
    assertTrue(repo.session.value.isAuthenticated)
    return repo
  }

  private fun ImportViewModel.settle() = awaitCondition("import view model did not settle") {
    scheduler.advanceUntilIdle()
    compute.scheduler.advanceUntilIdle()
    scheduler.advanceUntilIdle()
    val s = uiState.value
    !s.isParsingFile && !s.isTransforming && !s.isImporting
  }

  private fun ImportViewModel.load(csv: String, name: String = "links.csv") {
    docs.put("content://doc/$name", name, csv)
    onFilePicked("content://doc/$name")
    settle()
  }

  private fun sentSlugs(rec: Recorded): List<String> =
    linksOf(rec).map { it.jsonObject["slug"]!!.jsonPrimitive.content }

  private fun linksOf(rec: Recorded): List<JsonElement> =
    Json.parseToJsonElement(rec.body).jsonObject["links"]!!.jsonArray

  /** A server answer for one chunk: every row gets [status] (`skipped` means the slug already exists). */
  private fun chunkReply(rec: Recorded, status: String = "created"): Reply {
    val slugs = sentSlugs(rec)
    val reason = if (status == "skipped") ""","reason":"slug_exists"""" else ""
    val results = slugs.mapIndexed { i, slug -> """{"index":$i,"slug":"$slug","status":"$status"$reason}""" }
    val created = if (status == "created") slugs.size else 0
    val skipped = if (status == "skipped") slugs.size else 0
    return Reply(
      200,
      """{"version":1,"onConflict":"skip","summary":{"total":${slugs.size},"created":$created,""" +
        """"updated":0,"skipped":$skipped,"failed":0},"results":[${results.joinToString(",")}]}""",
    )
  }

  private val twoRowCsv = "url,name\nhttps://example.com/a,Alpha\nhttps://example.com/b,Beta"

  // --- file read and transforms (§5.5, §6.1) ---

  @Test
  fun filePick_readsThroughTheDocumentStoreWithThe10MbCap_andParsesOffMain() {
    val vm = importViewModel(signedInRepository())
    docs.put("content://doc/1", "links.csv", twoRowCsv)

    vm.onFilePicked("content://doc/1")
    assertTrue(vm.uiState.value.isParsingFile)
    scheduler.advanceUntilIdle()
    // The main dispatcher is idle, yet the file is not parsed: the parse waits on the transform dispatcher.
    assertTrue("parsing must not run on the main dispatcher", vm.uiState.value.isParsingFile)
    assertEquals("links.csv", vm.uiState.value.fileName)

    vm.settle()
    assertEquals(listOf(ImportViewModel.MAX_IMPORT_BYTES), docs.readLimits)
    assertEquals(10L * 1024 * 1024, ImportViewModel.MAX_IMPORT_BYTES)
    assertEquals(ImportSourceFormat.CSV, vm.uiState.value.sourceFormat)
    assertEquals(2, vm.uiState.value.readyLinkCount)
  }

  @Test
  fun fileOverTheCap_isRejectedWithoutParsing() {
    val vm = importViewModel(signedInRepository())
    val big = "url\n" + "https://example.com/x\n".repeat(500_000)
    assertTrue(big.length > ImportViewModel.MAX_IMPORT_BYTES)

    vm.load(big, name = "big.csv")

    val state = vm.uiState.value
    assertEquals("The file is larger than 10 MB.", state.parseError)
    assertEquals(ImportSourceFormat.NONE, state.sourceFormat)
    assertFalse(state.canStartImport)
  }

  @Test
  fun mappingEdits_transformOffMain_andCancelThePreviousTransform() {
    val vm = importViewModel(signedInRepository())
    vm.load(twoRowCsv)
    assertEquals(listOf("Alpha", "Beta"), vm.uiState.value.transformedResult!!.validItems.map { it.link.title })

    // A debounced constant edit, then an immediate one: the first transform must never land.
    vm.updateConstantValue(ImportTargetField.TITLE, "Hello")
    vm.updateFieldMode(ImportTargetField.TITLE, FieldMappingMode.OMIT)
    assertEquals(FieldMappingMode.OMIT, vm.uiState.value.fieldMapping[ImportTargetField.TITLE]?.mode)
    assertTrue(vm.uiState.value.isTransforming)
    assertFalse("no import while a transform runs", vm.uiState.value.canStartImport)
    scheduler.advanceUntilIdle()
    assertTrue("the transform must not run on the main dispatcher", vm.uiState.value.isTransforming)

    vm.settle()
    assertEquals(listOf(null, null), vm.uiState.value.transformedResult!!.validItems.map { it.link.title })
    assertEquals(FieldMappingMode.OMIT, vm.uiState.value.fieldMapping[ImportTargetField.TITLE]?.mode)
  }

  // --- slash dates (§6.1) ---

  @Test
  fun slashDates_arePreselectedByDetection_andTheToggleRerunsTheTransform() {
    val vm = importViewModel(signedInRepository())
    vm.load("url,expires\nhttps://example.com/a,25/12/2030\nhttps://example.com/b,01/02/2030")
    var state = vm.uiState.value
    assertEquals(SlashDateDetection.DETECTED, state.slashDateDetection)
    assertEquals(SlashDateOrder.DAY_FIRST, state.slashDateOrder)
    assertEquals(
      listOf("2030-12-25T00:00:00.000Z", "2030-02-01T00:00:00.000Z"),
      state.transformedResult!!.validItems.map { it.link.expiresAt },
    )

    vm.setSlashDateOrder(SlashDateOrder.MONTH_FIRST)
    assertTrue(vm.uiState.value.isTransforming)
    scheduler.advanceUntilIdle()
    assertTrue("the transform must not run on the main dispatcher", vm.uiState.value.isTransforming)
    vm.settle()
    state = vm.uiState.value
    assertEquals(SlashDateOrder.MONTH_FIRST, state.slashDateOrder)
    assertEquals(listOf("2030-01-02T00:00:00.000Z"), state.transformedResult!!.validItems.map { it.link.expiresAt })
    assertEquals("25/12/2030 has no month 25", 1, state.transformedResult!!.clientErrors.size)

    // The user's choice survives a mapping edit.
    vm.updateFieldMode(ImportTargetField.TITLE, FieldMappingMode.OMIT)
    vm.settle()
    assertEquals(SlashDateOrder.MONTH_FIRST, vm.uiState.value.slashDateOrder)
  }

  @Test
  fun slashDates_notDetected_conflicting_orAbsent() {
    val vm = importViewModel(signedInRepository())
    vm.load("url,expires\nhttps://example.com/a,01/02/2030")
    assertEquals(SlashDateDetection.NOT_DETECTED, vm.uiState.value.slashDateDetection)
    assertEquals(SlashDateOrder.MONTH_FIRST, vm.uiState.value.slashDateOrder)

    vm.load("url,expires\nhttps://example.com/a,25/12/2030\nhttps://example.com/b,12/25/2030")
    assertEquals(SlashDateDetection.CONFLICTING, vm.uiState.value.slashDateDetection)
    assertEquals(1, vm.uiState.value.transformedResult!!.clientErrors.size)

    vm.load("url,expires\nhttps://example.com/a,2030/12/25")
    assertEquals(SlashDateDetection.NONE, vm.uiState.value.slashDateDetection)
    assertEquals(
      listOf("2030-12-25T00:00:00.000Z"),
      vm.uiState.value.transformedResult!!.validItems.map { it.link.expiresAt },
    )
  }

  // --- idempotent import (§6.2) ---

  @Test
  fun retryAfterInterruption_resendsTheSameSlugs_andReportsTheUncertainRowsAsAlreadyImported() {
    val repo = signedInRepository()
    var importCalls = 0
    http.handler = { rec ->
      when (rec.path) {
        FakeHttp.IMPORT -> if (++importCalls == 1) throw IOException("connection reset") else chunkReply(rec, "skipped")
        else -> FakeHttp.principal()
      }
    }
    val vm = importViewModel(repo)
    vm.load("url\nhttps://example.com/a\nhttps://example.com/b")

    vm.startImport()
    vm.settle()
    assertTrue(vm.uiState.value.canRetryFailedImport)
    vm.retryFailedImport()
    vm.settle()

    val sent = http.calls(FakeHttp.IMPORT).map(::sentSlugs)
    assertEquals(2, sent.size)
    assertEquals("a retry must re-send the same client slugs", sent[0], sent[1])
    assertEquals(2, sent[0].toSet().size)
    sent[0].forEach { assertEquals(8, it.length) }
    assertEquals(sent[0], vm.uiState.value.uploadItems.map { it.link.slug })

    val result = vm.uiState.value.result!!
    assertEquals("the results table shows the assigned slugs", sent[0], result.results.map { it.slug })
    result.results.forEach { assertEquals(ImportViewModel.INTERRUPTED_ATTEMPT_REASON, it.reason) }
  }

  @Test
  fun retryAfterInterruption_keepsADuplicateInBatchReason() {
    val repo = signedInRepository()
    var importCalls = 0
    http.handler = { rec ->
      when (rec.path) {
        FakeHttp.IMPORT -> if (++importCalls == 1) {
          throw IOException("connection reset")
        } else {
          val slugs = sentSlugs(rec)
          Reply(
            200,
            """{"version":1,"onConflict":"skip","summary":{"total":2,"created":0,"updated":0,"skipped":2,""" +
              """"failed":0},"results":[{"index":0,"slug":"${slugs[0]}","status":"skipped","reason":"slug_exists"},""" +
              """{"index":1,"slug":"${slugs[1]}","status":"skipped","reason":"duplicate_in_batch"}]}""",
          )
        }

        else -> FakeHttp.principal()
      }
    }
    val vm = importViewModel(repo)
    vm.load("url\nhttps://example.com/a\nhttps://example.com/b")

    vm.startImport()
    vm.settle()
    vm.retryFailedImport()
    vm.settle()

    val reasons = vm.uiState.value.result!!.results.map { it.reason }
    assertEquals(listOf(ImportViewModel.INTERRUPTED_ATTEMPT_REASON, "duplicate_in_batch"), reasons)
  }

  @Test
  fun cancelThenRetry_keepsTheSlugs() {
    val repo = signedInRepository()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    var importCalls = 0
    http.handler = { rec ->
      when (rec.path) {
        FakeHttp.IMPORT -> {
          if (++importCalls == 1) {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
          }
          chunkReply(rec)
        }

        else -> FakeHttp.principal()
      }
    }
    val vm = importViewModel(repo)
    vm.load("url\nhttps://example.com/a")

    vm.startImport()
    scheduler.runCurrent()
    assertTrue(entered.await(5, TimeUnit.SECONDS))
    vm.cancelImport()
    release.countDown()
    vm.settle()
    assertTrue(vm.uiState.value.importError!!.startsWith("Import cancelled"))
    assertTrue(vm.uiState.value.canRetryFailedImport)

    vm.retryFailedImport()
    vm.settle()
    val sent = http.calls(FakeHttp.IMPORT).map(::sentSlugs)
    assertEquals(2, sent.size)
    assertEquals(sent[0], sent[1])
    assertNull(vm.uiState.value.importError)
  }

  // --- resume after an automatic session end (§6.2 step 6, D23) ---

  /** Leaves a [me.azraftaohid.redirect.domain.model.PendingImport] of 250 rows: chunk 1 done, chunk 2 hit a 401. */
  private fun repositoryWithPendingImport(): Pair<RedirectRepository, List<String>> {
    val repo = signedInRepository()
    var importCalls = 0
    http.handler = { rec ->
      when (rec.path) {
        FakeHttp.IMPORT -> if (++importCalls == 1) chunkReply(rec) else FakeHttp.error(401)
        else -> FakeHttp.principal()
      }
    }
    val items = (0 until 250).map { ImportLinkInput(slug = "s%07d".format(it), targetUrl = "https://example.com/$it") }
    val interrupted = runCatchingInterrupted { repo.importLinks(items, ImportConflictMode.SKIP) }
    assertNotNull(interrupted)
    assertFalse("the 401 ends the session", repo.session.value.isAuthenticated)
    assertNotNull(repo.pendingImport.value)
    return repo to items.map { it.slug!! }
  }

  private fun runCatchingInterrupted(block: suspend () -> Unit): ImportInterruptedException? = try {
    runBlocking { block() }
    null
  } catch (e: ImportInterruptedException) {
    e
  }

  private fun RedirectRepository.signInAgain(baseUrl: String = stale.baseUrl) {
    http.handler = { FakeHttp.principal() }
    assertTrue(runBlocking { connect(baseUrl, "tok-2", "", "") }.isSuccess)
  }

  @Test
  fun resumePrompt_showsOnlyForASameServerPendingImport_andNeverResumesByItself() {
    val (repo, _) = repositoryWithPendingImport()
    val signedOutVm = importViewModel(repo)
    assertNull("no prompt while signed out", signedOutVm.resumePrompt.value)

    repo.signInAgain()
    val vm = importViewModel(repo)
    scheduler.advanceUntilIdle()
    assertEquals(ResumePrompt(processedCount = 200, totalCount = 250), vm.resumePrompt.value)

    val importsBefore = http.calls(FakeHttp.IMPORT).size
    Thread.sleep(50)
    scheduler.advanceUntilIdle()
    assertEquals("nothing resumes without the user", importsBefore, http.calls(FakeHttp.IMPORT).size)
    assertFalse(vm.uiState.value.isOpen)

    // A sign-in to another server drops the record.
    runBlocking { repo.signOut() }
    repo.signInAgain(baseUrl = "https://other.example.com")
    scheduler.advanceUntilIdle()
    assertNull(importViewModel(repo).resumePrompt.value)
  }

  @Test
  fun resume_resendsFromTheUncertainChunkWithTheSameSlugs_andShowsTheMergedReport() {
    val (repo, slugs) = repositoryWithPendingImport()
    repo.signInAgain()
    val vm = importViewModel(repo)
    scheduler.advanceUntilIdle()
    http.handler = { rec -> if (rec.path == FakeHttp.IMPORT) chunkReply(rec, "skipped") else FakeHttp.principal() }
    val importsBefore = http.calls(FakeHttp.IMPORT).size

    vm.resumePendingImport()
    assertTrue(vm.uiState.value.isOpen)
    assertTrue(vm.uiState.value.isResume)
    vm.settle()

    val resumed = http.calls(FakeHttp.IMPORT).drop(importsBefore).map(::sentSlugs)
    assertEquals(listOf(slugs.subList(200, 250)), resumed)
    val report = vm.uiState.value.result!!
    assertEquals(250, report.summary.total)
    assertEquals(200, report.summary.created)
    assertEquals(50, report.summary.skipped)
    assertEquals(slugs, report.results.map { it.slug })
    report.results.drop(200).forEach { assertEquals(ImportViewModel.INTERRUPTED_ATTEMPT_REASON, it.reason) }
    assertNull(repo.pendingImport.value)
    assertNull(vm.resumePrompt.value)
  }

  @Test
  fun discard_dropsThePendingImport() {
    val (repo, _) = repositoryWithPendingImport()
    repo.signInAgain()
    val vm = importViewModel(repo)
    scheduler.advanceUntilIdle()
    assertNotNull(vm.resumePrompt.value)

    vm.discardPendingImport()
    scheduler.advanceUntilIdle()

    assertNull(repo.pendingImport.value)
    assertNull(vm.resumePrompt.value)
  }

  @Test
  fun assignClientSlugs_gives8CharUniqueSlugsOnlyToSluglessRows() {
    val links = listOf("keep", null, "", null).mapIndexed { i, slug ->
      ValidTransformedImportItem(i, ImportLinkInput(slug = slug, targetUrl = "https://example.com/$i"))
    } +
      (4 until 2_000).map { i -> ValidTransformedImportItem(i, ImportLinkInput(targetUrl = "https://example.com/$i")) }

    val assigned = ImportViewModel.assignClientSlugs(links)

    assertEquals("keep", assigned[0].link.slug)
    assertEquals(links.map { it.originalIndex }, assigned.map { it.originalIndex })
    val generated = assigned.drop(1).map { it.link.slug!! }
    generated.forEach {
      assertEquals(8, it.length)
      assertNull(ValidationUtils.validateSlug(it))
    }
    val all = assigned.map { it.link.slug!!.lowercase() }
    assertEquals(all.size, all.toSet().size)
  }
}
