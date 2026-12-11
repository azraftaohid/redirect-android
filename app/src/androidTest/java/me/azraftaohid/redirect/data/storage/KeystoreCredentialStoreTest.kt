package me.azraftaohid.redirect.data.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.azraftaohid.redirect.domain.model.ServerConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class KeystoreCredentialStoreTest {
  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private val prefs: SharedPreferences =
    context.getSharedPreferences(KeystoreCredentialStore.PREFS_FILE, Context.MODE_PRIVATE)
  private val store = KeystoreCredentialStore(context)

  private val config = ServerConfig(
    baseUrl = "https://go.example.com",
    apiToken = "tok-secret",
    tokenSetAtMillis = 1_700_000_000_000L,
    cfAccessClientId = "cf-id",
    cfAccessClientSecret = "cf-secret",
  )

  @Before
  fun setUp() {
    store.clear(keepBaseUrl = false)
  }

  @After
  fun tearDown() {
    store.clear(keepBaseUrl = false)
  }

  @Test
  fun saveThenLoad_roundTripsAndStoresNoPlaintext() {
    store.save(config)

    assertEquals(StoredCredentials(config, wasReset = false), store.load())
    val blob = prefs.getString(KeystoreCredentialStore.KEY_CONFIG, null).orEmpty()
    assertFalse(blob.isEmpty())
    listOf(config.apiToken, config.cfAccessClientSecret, config.baseUrl).forEach {
      assertFalse("plaintext '$it' in stored blob", blob.contains(it))
    }
    assertEquals(setOf(KeystoreCredentialStore.KEY_CONFIG), prefs.all.keys)
  }

  @Test
  fun corruptedBlob_resetsAndDeletesEntryAndKey() {
    store.save(config)
    val original = prefs.getString(KeystoreCredentialStore.KEY_CONFIG, null)!!
    val tampered = original.dropLast(4) + if (original.endsWith("AAAA")) "BBBB" else "AAAA"
    assertNotEquals(original, tampered)
    prefs.edit().putString(KeystoreCredentialStore.KEY_CONFIG, tampered).commit()

    val loaded = store.load()

    assertTrue(loaded.wasReset)
    assertEquals(ServerConfig(), loaded.config)
    assertNull(prefs.getString(KeystoreCredentialStore.KEY_CONFIG, null))
    assertFalse(androidKeyStore().containsAlias(KeystoreCredentialStore.KEY_ALIAS))
    assertEquals(StoredCredentials(ServerConfig(), wasReset = false), store.load())
  }

  @Test
  fun missingKey_resets() {
    store.save(config)
    androidKeyStore().deleteEntry(KeystoreCredentialStore.KEY_ALIAS)

    val loaded = store.load()

    assertTrue(loaded.wasReset)
    assertNull(prefs.getString(KeystoreCredentialStore.KEY_CONFIG, null))
  }

  @Test
  fun clearKeepingBaseUrl_keepsOnlyBaseUrl() {
    store.save(config)

    store.clear(keepBaseUrl = true)

    assertEquals(StoredCredentials(ServerConfig(baseUrl = config.baseUrl), wasReset = false), store.load())
  }

  private fun androidKeyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
}
