package me.azraftaohid.redirect.ui.screens.auth

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.R
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.ui.components.AppLogoMark
import me.azraftaohid.redirect.ui.components.CopyIcon
import me.azraftaohid.redirect.ui.components.bringIntoViewOnFocus
import me.azraftaohid.redirect.ui.components.focusBringIntoViewAnchor
import me.azraftaohid.redirect.ui.components.focusBringIntoViewport
import me.azraftaohid.redirect.ui.components.maskSecretSemantics
import me.azraftaohid.redirect.ui.components.rememberCopyConfirmation
import me.azraftaohid.redirect.ui.components.rememberFocusBringIntoViewState
import me.azraftaohid.redirect.ui.components.shouldShowCopySnackbar
import me.azraftaohid.redirect.ui.theme.LocalSemanticColors
import me.azraftaohid.redirect.ui.theme.MonoFontFamily

private const val WRANGLER_KV_CMD =
  "pnpm --filter @redirect/api exec wrangler kv key get initial_token --binding AUTH_TOKENS --local"

private enum class AuthFocusField {
  SERVER_URL,
  API_TOKEN,
  CF_CLIENT_ID,
  CF_CLIENT_SECRET,
}

@Composable
fun AuthScreen(
  viewModel: AuthViewModel,
  modifier: Modifier = Modifier,
  snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
  showCopySnackbar: Boolean = shouldShowCopySnackbar(),
) {
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  val semantic = LocalSemanticColors.current
  val wranglerCopy = rememberCopyConfirmation()
  val session by viewModel.session.collectAsStateWithLifecycle()
  val form by viewModel.uiState.collectAsStateWithLifecycle()

  // Secrets stay out of ViewModel state (R7); they reach the ViewModel only on submit.
  val apiToken = rememberTextFieldState(session.config.apiToken)
  val cfClientSecret = rememberTextFieldState(session.config.cfAccessClientSecret)
  var showToken by rememberSaveable { mutableStateOf(false) }

  val scrollState = rememberScrollState()
  val focusState = rememberFocusBringIntoViewState<AuthFocusField>(
    revealAnchorFor = { it != AuthFocusField.SERVER_URL },
    refreshKey = form.zeroTrustExpanded,
  )

  val submitConnect: () -> Unit = { viewModel.connect(apiToken.text.toString(), cfClientSecret.text.toString()) }

  Box(
    modifier = modifier
      .fillMaxSize()
      .imePadding()
      .focusBringIntoViewport(focusState)
      .verticalScroll(scrollState)
      .padding(horizontal = 20.dp, vertical = 24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier = Modifier
        .widthIn(max = 520.dp)
        .fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      AppLogoMark(size = 56.dp)

      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = stringResource(R.string.auth_title),
          style = MaterialTheme.typography.headlineMedium,
          textAlign = TextAlign.Center,
        )
        Text(
          text = stringResource(R.string.auth_subtitle),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
      }

      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
      ) {
        Column(
          modifier = Modifier.padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          val authError = session.authError
          if (!authError.isNullOrBlank()) {
            Surface(
              color = semantic.dangerBg,
              border = BorderStroke(1.dp, semantic.dangerBorder),
              shape = MaterialTheme.shapes.small,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("auth_error_banner"),
            ) {
              Column {
                Text(
                  text = authError,
                  style = MaterialTheme.typography.bodySmall,
                  color = semantic.dangerText,
                  modifier = Modifier.padding(10.dp),
                )
                if (form.connectNeedsZeroTrust && !form.zeroTrustExpanded) {
                  TextButton(
                    onClick = viewModel::expandZeroTrust,
                    modifier = Modifier
                      .align(Alignment.End)
                      .heightIn(min = 48.dp)
                      .testTag("auth_configure_zero_trust_button"),
                  ) {
                    Text("Configure Zero Trust", color = semantic.dangerText)
                  }
                }
              }
            }
          }

          OutlinedTextField(
            value = form.baseUrl,
            onValueChange = viewModel::onBaseUrlChange,
            label = { Text(stringResource(R.string.auth_server_url_label)) },
            placeholder = { Text(stringResource(R.string.auth_server_url_placeholder)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Uri,
              imeAction = ImeAction.Next,
            ),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
            modifier = Modifier
              .fillMaxWidth()
              .bringIntoViewOnFocus(focusState, AuthFocusField.SERVER_URL)
              .testTag("auth_server_url_input"),
          )

          if (ValidationUtils.usesCleartext(form.baseUrl)) {
            InsecureConnectionWarning()
          }

          OutlinedSecureTextField(
            state = apiToken,
            label = { Text(stringResource(R.string.auth_token_label)) },
            placeholder = { Text(stringResource(R.string.auth_token_placeholder)) },
            textObfuscationMode = if (showToken) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Password,
              imeAction = if (form.zeroTrustExpanded) ImeAction.Next else ImeAction.Done,
            ),
            onKeyboardAction = KeyboardActionHandler { moveFocus ->
              if (form.zeroTrustExpanded) moveFocus() else submitConnect()
            },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
            trailingIcon = {
              IconButton(
                onClick = { showToken = !showToken },
                modifier = Modifier.testTag("auth_toggle_token_visibility"),
              ) {
                Icon(
                  imageVector = if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                  contentDescription = stringResource(
                    if (showToken) R.string.auth_hide_token else R.string.auth_show_token,
                  ),
                )
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .bringIntoViewOnFocus(focusState, AuthFocusField.API_TOKEN)
              .maskSecretSemantics(apiToken, masked = !showToken)
              .testTag("auth_token_input"),
          )

          // Expandable Cloudflare Zero Trust section
          Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = MaterialTheme.shapes.medium,
          ) {
            Column(modifier = Modifier.fillMaxWidth()) {
              TextButton(
                onClick = viewModel::toggleZeroTrust,
                modifier = Modifier
                  .fillMaxWidth()
                  .semantics { stateDescription = if (form.zeroTrustExpanded) "Expanded" else "Collapsed" }
                  .testTag("auth_zero_trust_toggle"),
              ) {
                Icon(
                  imageVector = Icons.Filled.Security,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                  text = stringResource(R.string.auth_zero_trust_title),
                  style = MaterialTheme.typography.labelLarge,
                  modifier = Modifier.weight(1f),
                )
                Icon(
                  imageVector = if (form.zeroTrustExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                  contentDescription = null,
                )
              }

              AnimatedVisibility(visible = form.zeroTrustExpanded) {
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                  verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  OutlinedTextField(
                    value = form.cfClientId,
                    onValueChange = viewModel::onCfClientIdChange,
                    label = { Text(stringResource(R.string.auth_cf_client_id)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    modifier = Modifier
                      .fillMaxWidth()
                      .bringIntoViewOnFocus(focusState, AuthFocusField.CF_CLIENT_ID)
                      .testTag("auth_cf_client_id_input"),
                  )
                  OutlinedSecureTextField(
                    state = cfClientSecret,
                    label = { Text(stringResource(R.string.auth_cf_client_secret)) },
                    keyboardOptions = KeyboardOptions(
                      keyboardType = KeyboardType.Password,
                      imeAction = ImeAction.Done,
                    ),
                    onKeyboardAction = KeyboardActionHandler { submitConnect() },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    modifier = Modifier
                      .fillMaxWidth()
                      .bringIntoViewOnFocus(focusState, AuthFocusField.CF_CLIENT_SECRET)
                      .maskSecretSemantics(cfClientSecret)
                      .testTag("auth_cf_client_secret_input"),
                  )
                }
              }
            }
          }

          Box(
            modifier = Modifier
              .fillMaxWidth()
              .focusBringIntoViewAnchor(focusState)
              .padding(bottom = 4.dp),
          ) {
            Button(
              onClick = submitConnect,
              enabled = !session.isConnecting,
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("auth_connect_button"),
            ) {
              if (session.isConnecting) {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.auth_connecting))
              } else {
                Text(stringResource(R.string.auth_connect))
              }
            }
          }
        }
      }

      // First-time KV initial_token bootstrap card
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.medium,
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          TextButton(
            onClick = viewModel::toggleKvHelp,
            modifier = Modifier
              .fillMaxWidth()
              .semantics { stateDescription = if (form.kvHelpExpanded) "Expanded" else "Collapsed" }
              .testTag("auth_kv_help_toggle"),
          ) {
            Icon(
              imageVector = Icons.Filled.Key,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
              text = stringResource(R.string.auth_kv_help_title),
              style = MaterialTheme.typography.labelLarge,
              modifier = Modifier.weight(1f),
            )
            Icon(
              imageVector = if (form.kvHelpExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
              contentDescription = null,
            )
          }

          AnimatedVisibility(visible = form.kvHelpExpanded) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Text(
                text = "If no static API_KEY secret is configured on your Worker, pinging the server generates an " +
                  "initial_token in Cloudflare KV. For a deployed Worker, open the Cloudflare Dashboard → " +
                  "Storage & Databases → KV → redirect-auth-tokens and copy initial_token.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("auth_kv_help_dashboard_path"),
              )
              Text(
                text = "Local development only (pnpm dev, --local KV):",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier = Modifier.padding(10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    text = WRANGLER_KV_CMD,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    modifier = Modifier.weight(1f),
                  )
                  IconButton(
                    onClick = {
                      scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Wrangler command", WRANGLER_KV_CMD)))
                        wranglerCopy.notifyCopied()
                        if (showCopySnackbar) snackbarHostState.showSnackbar("Wrangler command copied")
                      }
                    },
                    modifier = Modifier
                      .size(48.dp)
                      .testTag("auth_copy_wrangler_button"),
                  ) {
                    CopyIcon(
                      copied = wranglerCopy.copied,
                      contentDescription = stringResource(R.string.auth_copy_wrangler_cmd),
                      modifier = Modifier.size(18.dp),
                    )
                  }
                }
              }

              OutlinedButton(
                onClick = { viewModel.pingForInitialToken(cfClientSecret.text.toString()) },
                enabled = !form.isPinging && form.baseUrl.isNotBlank(),
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("auth_ping_bootstrap_button"),
              ) {
                if (form.isPinging) {
                  CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                  Icon(
                    imageVector = Icons.Filled.NetworkPing,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                }
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.auth_ping_server))
              }

              val pingMessage = when (val status = form.pingStatus) {
                PingStatus.Sent -> stringResource(R.string.auth_ping_sent)
                is PingStatus.Failed -> status.message
                null -> null
              }
              if (pingMessage != null) {
                Text(
                  text = pingMessage,
                  style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }
    }
  }
}

/** Persistent notice for an `http://` server URL (§4.2). Cleartext is allowed for any host (D3, D12). */
@Composable
private fun InsecureConnectionWarning(modifier: Modifier = Modifier) {
  val semantic = LocalSemanticColors.current
  Surface(
    color = semantic.warningBg,
    border = BorderStroke(1.dp, semantic.warningBorder),
    shape = MaterialTheme.shapes.small,
    modifier = modifier
      .fillMaxWidth()
      .testTag("insecure_connection_warning"),
  ) {
    Row(
      modifier = Modifier.padding(10.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.Top,
    ) {
      Icon(
        imageVector = Icons.Filled.WarningAmber,
        contentDescription = null,
        tint = semantic.warningText,
        modifier = Modifier.size(18.dp),
      )
      Text(
        text = INSECURE_CONNECTION_WARNING,
        style = MaterialTheme.typography.bodySmall,
        color = semantic.warningText,
      )
    }
  }
}

private const val INSECURE_CONNECTION_WARNING =
  "Unencrypted connection: your API token and Zero Trust secret are sent in plain text."
