package me.azraftaohid.redirect.data.storage

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import kotlinx.serialization.json.Json
import me.azraftaohid.redirect.domain.model.ServerConfig
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What [CredentialStore.load] found. [wasReset] means stored credentials existed but could not be read. */
data class StoredCredentials(val config: ServerConfig, val wasReset: Boolean)

/** Thrown by [CredentialStore.save] when credentials cannot be stored securely. Nothing is stored in that case. */
class CredentialSaveException(cause: Throwable? = null) :
  Exception("This device can't store credentials securely.", cause)

/**
 * Persists the one [ServerConfig]. Implementations block, so callers run them on `Dispatchers.IO`.
 * - [load] never throws: unreadable data is deleted and reported as [StoredCredentials.wasReset].
 * - [save] throws [CredentialSaveException] and never falls back to plaintext.
 * - [clear] never throws. With [keepBaseUrl] only the base URL survives; if even that cannot be stored, nothing does.
 */
interface CredentialStore {
  fun load(): StoredCredentials

  fun save(config: ServerConfig)

  fun clear(keepBaseUrl: Boolean)
}

/**
 * AES-256-GCM with a non-exportable `AndroidKeyStore` key. Stores `Base64(iv ‖ ciphertext)` of the JSON-encoded
 * [ServerConfig] under one entry of the private `credentials` preferences. `AndroidKeyStore` is touched only inside
 * [load], [save], and [clear], which are serialized by one lock.
 */
class KeystoreCredentialStore(context: Context) : CredentialStore {
  private val appContext: Context = context.applicationContext
  private val prefs: SharedPreferences by lazy { appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE) }
  private val json = Json { ignoreUnknownKeys = true }
  private val lock = Any()

  override fun load(): StoredCredentials {
    synchronized(lock) {
      val encoded = prefs.getString(KEY_CONFIG, null) ?: return StoredCredentials(ServerConfig(), wasReset = false)
      return try {
        val blob = Base64.decode(encoded, Base64.NO_WRAP)
        require(blob.size > IV_BYTES) { "Credential blob too short" }
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey
          ?: throw KeyStoreException("Credential key is missing")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
        val plain = cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
        StoredCredentials(json.decodeFromString(ServerConfig.serializer(), plain.decodeToString()), wasReset = false)
      } catch (_: GeneralSecurityException) {
        reset()
      } catch (_: ProviderException) {
        reset()
      } catch (_: IOException) {
        reset()
      } catch (_: IllegalArgumentException) {
        // Also covers kotlinx.serialization.SerializationException.
        reset()
      }
    }
  }

  override fun save(config: ServerConfig) {
    synchronized(lock) {
      val encoded = try {
        val cipher = encryptCipherHealingKey()
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "Unexpected IV length" }
        val ciphertext = cipher.doFinal(json.encodeToString(ServerConfig.serializer(), config).encodeToByteArray())
        Base64.encodeToString(iv + ciphertext, Base64.NO_WRAP)
      } catch (e: GeneralSecurityException) {
        throw CredentialSaveException(e)
      } catch (e: ProviderException) {
        throw CredentialSaveException(e)
      } catch (e: IOException) {
        throw CredentialSaveException(e)
      } catch (e: IllegalStateException) {
        throw CredentialSaveException(e)
      }
      if (!prefs.edit().putString(KEY_CONFIG, encoded).commit()) throw CredentialSaveException()
    }
  }

  override fun clear(keepBaseUrl: Boolean) {
    synchronized(lock) {
      val baseUrl = if (keepBaseUrl) load().config.baseUrl else ""
      if (baseUrl.isEmpty()) {
        deleteAll()
        return
      }
      try {
        save(ServerConfig(baseUrl = baseUrl))
      } catch (_: CredentialSaveException) {
        deleteAll()
      }
    }
  }

  private fun reset(): StoredCredentials {
    deleteAll()
    return StoredCredentials(ServerConfig(), wasReset = true)
  }

  /**
   * An encryption cipher. If the key fails, it is deleted and regenerated once, but only when it is orphaned (no stored
   * blob) or permanently broken: a transient failure must never destroy the key behind stored credentials.
   */
  private fun encryptCipherHealingKey(): Cipher = try {
    encryptCipher()
  } catch (e: GeneralSecurityException) {
    encryptCipherWithFreshKey(e)
  } catch (e: ProviderException) {
    encryptCipherWithFreshKey(e)
  }

  private fun encryptCipherWithFreshKey(failure: Exception): Cipher {
    val keyIsBroken = failure is KeyPermanentlyInvalidatedException || failure is UnrecoverableKeyException
    if (!keyIsBroken && prefs.contains(KEY_CONFIG)) throw failure
    deleteKey()
    return encryptCipher()
  }

  private fun encryptCipher(): Cipher =
    Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, getOrCreateKey()) }

  private fun deleteAll() {
    prefs.edit(commit = true) { remove(KEY_CONFIG) }
    deleteKey()
  }

  private fun deleteKey() {
    try {
      keyStore().deleteEntry(KEY_ALIAS)
    } catch (_: GeneralSecurityException) {
      // The entry is already gone, and with it every readable credential.
    } catch (_: IOException) {
    } catch (_: ProviderException) {
    }
  }

  private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

  private fun getOrCreateKey(): SecretKey {
    (keyStore().getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(KEY_BITS)
      .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
      .apply { init(spec) }
      .generateKey()
  }

  internal companion object {
    const val PREFS_FILE = "credentials"
    const val KEY_CONFIG = "server_config"
    const val KEY_ALIAS = "redirect_credentials_v1"
    private const val ANDROID_KEY_STORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private const val IV_BYTES = 12
  }
}
