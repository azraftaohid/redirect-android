package me.azraftaohid.redirect.data.storage

import me.azraftaohid.redirect.domain.model.ServerConfig

/** In-memory [CredentialStore] with the same contract as [KeystoreCredentialStore]. Robolectric has no Keystore. */
class FakeCredentialStore(initial: ServerConfig = ServerConfig()) : CredentialStore {
  @Volatile var stored: ServerConfig? = initial.takeUnless { it == ServerConfig() }
    private set

  /** The next [load] behaves like an unreadable blob: it deletes everything and reports a reset. */
  @Volatile var corruptOnNextLoad = false

  /** [save] throws [CredentialSaveException] while set, like a Keystore failure. */
  @Volatile var failSaves = false

  /** Threads that touched the store, to check it never runs on the main thread. */
  val accessThreads: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

  override fun load(): StoredCredentials {
    record()
    if (corruptOnNextLoad) {
      corruptOnNextLoad = false
      stored = null
      return StoredCredentials(ServerConfig(), wasReset = true)
    }
    return StoredCredentials(stored ?: ServerConfig(), wasReset = false)
  }

  override fun save(config: ServerConfig) {
    record()
    if (failSaves) throw CredentialSaveException()
    stored = config
  }

  override fun clear(keepBaseUrl: Boolean) {
    record()
    val baseUrl = stored?.baseUrl.orEmpty()
    stored = if (keepBaseUrl && baseUrl.isNotEmpty() && !failSaves) ServerConfig(baseUrl = baseUrl) else null
  }

  private fun record() {
    accessThreads += Thread.currentThread().name
  }
}
