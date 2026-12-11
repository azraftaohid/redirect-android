package me.azraftaohid.redirect

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.toRoute
import me.azraftaohid.redirect.data.network.RedirectApiClient
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.data.storage.CredentialStore
import me.azraftaohid.redirect.data.storage.KeystoreCredentialStore
import me.azraftaohid.redirect.platform.ContentResolverDocumentStore
import me.azraftaohid.redirect.platform.DocumentStore
import me.azraftaohid.redirect.ui.AppViewModel
import me.azraftaohid.redirect.ui.StatsRoute
import me.azraftaohid.redirect.ui.screens.auth.AuthViewModel
import me.azraftaohid.redirect.ui.screens.dashboard.DashboardViewModel
import me.azraftaohid.redirect.ui.screens.settings.ImportViewModel
import me.azraftaohid.redirect.ui.screens.settings.SettingsViewModel
import me.azraftaohid.redirect.ui.screens.share.ShareViewModel
import me.azraftaohid.redirect.ui.screens.stats.LinkStatsViewModel
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * Process-lifetime object graph. The only place that constructs `data/` and `platform/` implementations.
 * Test seam: a non-null [credentialStore] replaces [KeystoreCredentialStore], a non-null [documentStore] replaces
 * [ContentResolverDocumentStore], and [httpInterceptor] fakes HTTP. Production passes `null` for all three.
 */
class AppContainer(
  context: Context,
  credentialStore: CredentialStore? = null,
  documentStore: DocumentStore? = null,
  httpInterceptor: Interceptor? = null,
) {
  private val appContext: Context = context.applicationContext

  private val okHttpClient: OkHttpClient = RedirectApiClient.defaultOkHttpClient().let { base ->
    if (httpInterceptor == null) base else base.newBuilder().addInterceptor(httpInterceptor).build()
  }

  val repository: RedirectRepository = RedirectRepository(
    credentials = credentialStore ?: KeystoreCredentialStore(appContext),
    api = RedirectApiClient(okHttpClient),
  )

  val documentStore: DocumentStore = documentStore ?: ContentResolverDocumentStore(appContext)

  val viewModelFactory: ViewModelProvider.Factory = viewModelFactory {
    initializer { AppViewModel(repository) }
    initializer { AuthViewModel(repository) }
    initializer { DashboardViewModel(repository) }
    initializer { ShareViewModel(repository) }
    initializer { SettingsViewModel(repository, this@AppContainer.documentStore) }
    initializer { ImportViewModel(repository, this@AppContainer.documentStore) }
    initializer { LinkStatsViewModel(createSavedStateHandle().toRoute<StatsRoute>().linkId, repository) }
  }
}
