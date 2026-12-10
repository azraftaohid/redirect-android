package me.azraftaohid.redirect

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.azraftaohid.redirect.domain.util.ShareParser
import me.azraftaohid.redirect.domain.util.SharedPayload
import me.azraftaohid.redirect.ui.RedirectApp
import me.azraftaohid.redirect.ui.theme.RedirectTheme

class MainActivity : ComponentActivity() {
  private var pendingSharePayload by mutableStateOf<SharedPayload?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    if (savedInstanceState != null) {
      // A recreated activity still holds the original intent; never replay it.
      pendingSharePayload = savedInstanceState.restorePendingShare()
    } else if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
      handleShareIntent(intent)
    }

    val container = (application as RedirectApplication).container
    setContent {
      RedirectTheme {
        RedirectApp(
          viewModelFactory = container.viewModelFactory,
          repository = container.repository,
          pendingShare = pendingSharePayload,
          onConsumePendingShare = { pendingSharePayload = null },
        )
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleShareIntent(intent)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    pendingSharePayload?.let { payload ->
      outState.putString(KEY_PENDING_SHARE_URL, payload.url)
      outState.putString(KEY_PENDING_SHARE_TITLE, payload.title)
    }
  }

  private fun handleShareIntent(intent: Intent?) {
    if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
      val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
      val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
      val payload = ShareParser.extractSharedPayload(sharedText, sharedSubject)
      if (payload.url.isNotBlank() || payload.title.isNotBlank()) {
        pendingSharePayload = payload
      }
    }
  }

  private fun Bundle.restorePendingShare(): SharedPayload? {
    if (!containsKey(KEY_PENDING_SHARE_URL)) return null
    return SharedPayload(
      url = getString(KEY_PENDING_SHARE_URL).orEmpty(),
      title = getString(KEY_PENDING_SHARE_TITLE).orEmpty(),
    )
  }

  private companion object {
    const val KEY_PENDING_SHARE_URL = "pending_share_url"
    const val KEY_PENDING_SHARE_TITLE = "pending_share_title"
  }
}
