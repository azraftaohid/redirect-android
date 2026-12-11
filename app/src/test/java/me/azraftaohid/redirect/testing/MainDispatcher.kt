package me.azraftaohid.redirect.testing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Replaces `Dispatchers.Main` (and so `viewModelScope`) for JVM ViewModel tests. The default unconfined dispatcher
 * runs launched work eagerly; work that hops to `Dispatchers.IO` finishes on its own thread, so tests wait for it
 * with [awaitCondition].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(val dispatcher: TestDispatcher = UnconfinedTestDispatcher()) : TestWatcher() {
  override fun starting(description: Description) {
    Dispatchers.setMain(dispatcher)
  }

  override fun finished(description: Description) {
    Dispatchers.resetMain()
  }
}

/** Polls [condition] until it holds, failing after [timeoutMs]. */
fun awaitCondition(message: String = "condition not met in time", timeoutMs: Long = 5_000, condition: () -> Boolean) {
  val deadline = System.currentTimeMillis() + timeoutMs
  while (!condition()) {
    check(System.currentTimeMillis() < deadline) { message }
    Thread.sleep(5)
  }
}
