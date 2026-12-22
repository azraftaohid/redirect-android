package me.azraftaohid.redirect.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.azraftaohid.redirect.R
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.domain.util.DateUtils
import me.azraftaohid.redirect.platform.sensitiveClipData
import me.azraftaohid.redirect.ui.components.COPIED_LABEL
import me.azraftaohid.redirect.ui.components.CopyIcon
import me.azraftaohid.redirect.ui.components.StatusPill
import me.azraftaohid.redirect.ui.components.maskSecretSemantics
import me.azraftaohid.redirect.ui.components.rememberCopyConfirmation
import me.azraftaohid.redirect.ui.components.shouldShowCopySnackbar
import me.azraftaohid.redirect.ui.theme.LocalSemanticColors
import me.azraftaohid.redirect.ui.theme.MonoFontFamily

@Composable
fun SettingsScreen(
  viewModel: SettingsViewModel,
  importViewModel: ImportViewModel,
  session: SessionState,
  snackbarHostState: SnackbarHostState,
  modifier: Modifier = Modifier,
  showCopySnackbar: Boolean = shouldShowCopySnackbar(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val importState by importViewModel.uiState.collectAsStateWithLifecycle()
  val resumePrompt by importViewModel.resumePrompt.collectAsStateWithLifecycle()
  val clipboard = LocalClipboard.current
  val scope = rememberCoroutineScope()
  val semantic = LocalSemanticColors.current

  var revealStoredToken by remember { mutableStateOf(false) }
  var showZeroTrustEditDialog by rememberSaveable { mutableStateOf(false) }

  val exportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/json"),
  ) { uri ->
    if (uri != null) viewModel.exportTo(uri.toString())
  }

  val principalKind = session.principal?.kind
  val canManageTokens = SettingsViewModel.canManageTokens(principalKind)
  val isEnvKeySession = principalKind == "env"

  // Tokens load only once Settings is shown, never on launch or share (E1).
  LaunchedEffect(Unit) { viewModel.onScreenEntered() }

  LaunchedEffect(viewModel) {
    viewModel.events.collect { event ->
      when (event) {
        is SettingsEvent.ShowMessage -> snackbarHostState.showSnackbar(event.text)
      }
    }
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .imePadding()
      .testTag("settings_list"),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    // Current Session card
    item(key = "session") {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text(
            text = stringResource(R.string.settings_session_title),
            style = MaterialTheme.typography.titleLarge,
          )

          SessionDetailRow(
            label = stringResource(R.string.settings_server_url),
            value = session.config.baseUrl,
            mono = true,
          )

          val zeroTrustStatus: @Composable (Modifier) -> Unit = { statusModifier ->
            Column(modifier = statusModifier) {
              Text(
                text = stringResource(R.string.settings_zero_trust),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(
                text = stringResource(
                  if (session.config.hasZeroTrust) {
                    R.string.settings_zero_trust_enabled
                  } else {
                    R.string.settings_zero_trust_disabled
                  },
                ),
                style = MaterialTheme.typography.bodyMedium,
              )
            }
          }
          val configureZeroTrustButton: @Composable () -> Unit = {
            TextButton(
              onClick = { showZeroTrustEditDialog = true },
              modifier = Modifier.testTag("settings_edit_zero_trust_button"),
            ) {
              Icon(Icons.Filled.Security, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(4.dp))
              Text("Configure")
            }
          }
          // At large font scales a side-by-side row leaves the status too narrow and breaks words mid-way.
          if (LocalConfiguration.current.fontScale >= 1.5f) {
            Column(modifier = Modifier.fillMaxWidth()) {
              zeroTrustStatus(Modifier.fillMaxWidth())
              configureZeroTrustButton()
            }
          } else {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              zeroTrustStatus(Modifier.weight(1f))
              configureZeroTrustButton()
            }
          }

          val principalLabel = when (session.principal?.kind) {
            "env" -> "Master Secret (API_KEY)"
            "initial" -> "Initial Token"
            else -> session.principal?.name ?: "Verified Token"
          }
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = stringResource(R.string.settings_principal),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (session.principal != null) {
              StatusPill(
                label = principalLabel,
                bg = semantic.successBg,
                fg = semantic.successText,
                border = semantic.successBorder,
              )
            } else {
              PrincipalNotVerifiedRow(
                connectivityError = session.connectivityError,
                isReverifying = uiState.isReverifying,
                onReverify = viewModel::reverify,
              )
            }
          }

          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = stringResource(R.string.settings_stored_token),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
              color = MaterialTheme.colorScheme.surfaceContainer,
              shape = MaterialTheme.shapes.small,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                val rawTok = session.config.apiToken
                val copyConfirmation = rememberCopyConfirmation()
                val masked = if (rawTok.length <= 8) "••••••••" else "${rawTok.take(4)}••••••••${rawTok.takeLast(4)}"
                Text(
                  text = if (revealStoredToken) rawTok else masked,
                  style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                  modifier = Modifier.weight(1f),
                )
                IconButton(
                  onClick = { revealStoredToken = !revealStoredToken },
                  modifier = Modifier.testTag("settings_toggle_token_visibility"),
                ) {
                  Icon(
                    imageVector = if (revealStoredToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = if (revealStoredToken) "Hide token" else "Show token",
                    modifier = Modifier.size(18.dp),
                  )
                }
                IconButton(
                  onClick = {
                    scope.launch {
                      clipboard.setClipEntry(ClipEntry(sensitiveClipData("API token", rawTok)))
                      copyConfirmation.notifyCopied()
                      if (showCopySnackbar) snackbarHostState.showSnackbar("Token copied")
                    }
                  },
                  modifier = Modifier.testTag("settings_copy_stored_token"),
                ) {
                  CopyIcon(
                    copied = copyConfirmation.copied,
                    contentDescription = "Copy token",
                    modifier = Modifier.size(18.dp),
                  )
                }
              }
            }
          }

          OutlinedButton(
            onClick = viewModel::signOut,
            enabled = !uiState.isSigningOut,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.dangerText),
            border = BorderStroke(1.dp, semantic.dangerBorder),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("settings_sign_out_button"),
          ) {
            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_sign_out))
          }
        }
      }
    }

    // Active API Tokens card
    item(key = "tokens") {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          val tokensTitle: @Composable (Modifier) -> Unit = { titleModifier ->
            Text(
              text = stringResource(R.string.settings_tokens_title),
              style = MaterialTheme.typography.titleLarge,
              modifier = titleModifier,
            )
          }
          val refreshTokensButton: @Composable () -> Unit = {
            if (canManageTokens) {
              TextButton(
                onClick = { viewModel.refreshTokens() },
                enabled = !uiState.isLoadingTokens,
                modifier = Modifier.testTag("settings_refresh_tokens_button"),
              ) {
                Text("Refresh")
              }
            }
          }
          // The title takes the remaining width so "Refresh" keeps its own; at large font scales they stack.
          if (LocalConfiguration.current.fontScale >= 1.5f) {
            Column(modifier = Modifier.fillMaxWidth()) {
              tokensTitle(Modifier.fillMaxWidth())
              refreshTokensButton()
            }
          } else {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              tokensTitle(Modifier.weight(1f))
              refreshTokensButton()
            }
          }

          if (!canManageTokens) {
            Surface(
              color = semantic.neutralBg,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              shape = MaterialTheme.shapes.small,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_tokens_restricted_banner"),
            ) {
              Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
              ) {
                Icon(
                  imageVector = Icons.Filled.Info,
                  contentDescription = null,
                  tint = semantic.neutralText,
                  modifier = Modifier.size(18.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Text(
                    text = stringResource(R.string.settings_tokens_restricted_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = semantic.neutralText,
                  )
                  Text(
                    text = stringResource(R.string.settings_tokens_restricted_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          } else {
            if (isEnvKeySession) {
              Surface(
                color = semantic.warningBg,
                border = BorderStroke(1.dp, semantic.warningBorder),
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("settings_lockdown_banner"),
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  verticalAlignment = Alignment.Top,
                ) {
                  Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = null,
                    tint = semantic.warningText,
                    modifier = Modifier.size(18.dp),
                  )
                  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                      text = stringResource(R.string.settings_lockdown_title),
                      style = MaterialTheme.typography.labelLarge,
                      color = semantic.warningText,
                    )
                    Text(
                      text = stringResource(R.string.settings_lockdown_body),
                      style = MaterialTheme.typography.bodySmall,
                      color = semantic.warningText,
                    )
                  }
                }
              }
            } else {
              val createButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                Button(
                  onClick = { viewModel.openCreateToken() },
                  modifier = buttonModifier
                    .heightIn(min = 48.dp)
                    .testTag("settings_create_token_button"),
                ) {
                  Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text(stringResource(R.string.settings_create_token))
                }
              }
              val rotateButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                OutlinedButton(
                  onClick = { viewModel.requestRotateInitial() },
                  modifier = buttonModifier
                    .heightIn(min = 48.dp)
                    .testTag("settings_rotate_initial_button"),
                ) {
                  Icon(Icons.Filled.Autorenew, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text(stringResource(R.string.settings_rotate_initial))
                }
              }
              if (LocalConfiguration.current.fontScale >= 1.5f) {
                Column(
                  modifier = Modifier.fillMaxWidth(),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  createButton(Modifier.fillMaxWidth())
                  rotateButton(Modifier.fillMaxWidth())
                }
              } else {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  createButton(Modifier.weight(1f))
                  rotateButton(Modifier.weight(1f))
                }
              }
            }

            val customTokenCount = uiState.tokens.count { it.id != "initial" && it.isInitial != true }
            if (customTokenCount > 0) {
              OutlinedButton(
                onClick = { viewModel.requestRevokeAll() },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.dangerText),
                border = BorderStroke(1.dp, semantic.dangerBorder),
                modifier = Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .testTag("settings_revoke_all_custom_button"),
              ) {
                Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("${stringResource(R.string.settings_revoke_all_custom)} ($customTokenCount)")
              }
            }

            if (!uiState.tokensBannerMessage.isNullOrBlank()) {
              Surface(
                color = semantic.warningBg,
                border = BorderStroke(1.dp, semantic.warningBorder),
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                  .fillMaxWidth()
                  .testTag("settings_tokens_banner"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = uiState.tokensBannerMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warningText,
                    modifier = Modifier.weight(1f),
                  )
                  IconButton(onClick = { viewModel.dismissTokensBanner() }) {
                    Icon(
                      imageVector = Icons.Filled.Close,
                      contentDescription = "Dismiss notice",
                      tint = semantic.warningText,
                      modifier = Modifier.size(16.dp),
                    )
                  }
                }
              }
            }

            if (!uiState.tokensError.isNullOrBlank()) {
              Surface(
                color = semantic.dangerBg,
                border = BorderStroke(1.dp, semantic.dangerBorder),
                shape = MaterialTheme.shapes.small,
              ) {
                Text(
                  text = uiState.tokensError.orEmpty(),
                  style = MaterialTheme.typography.bodySmall,
                  color = semantic.dangerText,
                  modifier = Modifier.padding(10.dp),
                )
              }
            }

            if (uiState.isLoadingTokens) {
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(vertical = 16.dp),
                contentAlignment = Alignment.Center,
              ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
              }
            } else if (uiState.tokens.isEmpty()) {
              Text(
                text = "No managed KV tokens found.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              uiState.tokens.forEachIndexed { idx, tok ->
                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                  ) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      Text(
                        text = tok.name,
                        style = MaterialTheme.typography.titleSmall,
                      )
                      if (tok.isInitial == true || tok.id == "initial") {
                        StatusPill(
                          label = "Initial",
                          bg = semantic.warningBg,
                          fg = semantic.warningText,
                          border = semantic.warningBorder,
                        )
                      }
                    }
                    Text(
                      text = "${tok.preview} · Created ${DateUtils.formatLocalDate(tok.createdAt)}",
                      style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                      text = tok.expiresAt?.let { "Expires ${DateUtils.formatLocalDateTime(it)}" }
                        ?: "No expiration",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }

                  if (tok.id != "initial" && tok.isInitial != true) {
                    IconButton(
                      onClick = { viewModel.requestRevoke(tok) },
                      modifier = Modifier
                        .size(48.dp)
                        .testTag("revoke_token_${tok.id}"),
                    ) {
                      Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.settings_revoke),
                        tint = semantic.dangerText,
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    }

    resumePrompt?.let { prompt ->
      item(key = "resume_import") {
        ResumeImportCard(
          prompt = prompt,
          enabled = !importState.isImporting,
          onResume = importViewModel::resumePendingImport,
          onDiscard = importViewModel::discardPendingImport,
        )
      }
    }

    // Data Portability card
    item(key = "portability") {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.large,
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text(
            text = stringResource(R.string.settings_data_title),
            style = MaterialTheme.typography.titleLarge,
          )
          OutlinedButton(
            onClick = {
              val today = DateUtils.formatUtcDay(System.currentTimeMillis())
              exportLauncher.launch("redirect-links-$today.json")
            },
            enabled = !uiState.isExporting,
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("settings_export_button"),
          ) {
            if (uiState.isExporting) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
              Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_export_json))
          }

          if (!uiState.exportStatusMessage.isNullOrBlank()) {
            Text(
              text = uiState.exportStatusMessage.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          OutlinedButton(
            onClick = importViewModel::openImportDialog,
            enabled = !importState.isImporting,
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("settings_import_button"),
          ) {
            Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_import_json))
          }
        }
      }
    }
  }

  if (uiState.isCreateTokenOpen) {
    CreateTokenDialog(
      isSubmitting = uiState.isCreatingToken,
      error = uiState.createTokenError,
      onDismiss = { viewModel.closeCreateToken() },
      onCreate = { name, exp -> viewModel.createToken(name, exp) },
    )
  }

  uiState.revealedToken?.let { revealed ->
    val copyConfirmation = rememberCopyConfirmation()
    AlertDialog(
      onDismissRequest = { viewModel.dismissRevealedToken() },
      title = { Text(revealed.title) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = "Copy this token now. For security, the full token is only shown once.",
            style = MaterialTheme.typography.bodySmall,
            color = semantic.warningText,
          )
          Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = revealed.token,
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
              modifier = Modifier
                .padding(12.dp)
                .testTag("revealed_token_value"),
            )
          }
        }
      },
      confirmButton = {
        Button(
          onClick = {
            scope.launch {
              clipboard.setClipEntry(ClipEntry(sensitiveClipData("API token", revealed.token)))
              copyConfirmation.notifyCopied()
            }
          },
          modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag("copy_revealed_token_button"),
        ) {
          CopyIcon(copyConfirmation.copied, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(if (copyConfirmation.copied) COPIED_LABEL else "Copy Token")
        }
      },
      dismissButton = {
        TextButton(onClick = { viewModel.dismissRevealedToken() }) {
          Text("Done")
        }
      },
    )
  }

  if (uiState.showRotateConfirm) {
    AlertDialog(
      onDismissRequest = { if (!uiState.isRotating) viewModel.cancelRotateInitial() },
      title = { Text("Rotate Initial Token?") },
      text = {
        Text(
          "This generates a new initial token, invalidates the previous initial token, and updates your saved session token automatically.",
        )
      },
      confirmButton = {
        Button(
          onClick = { viewModel.confirmRotateInitial() },
          enabled = !uiState.isRotating,
          modifier = Modifier.testTag("confirm_rotate_initial_button"),
        ) {
          Text("Rotate")
        }
      },
      dismissButton = {
        TextButton(
          onClick = { viewModel.cancelRotateInitial() },
          enabled = !uiState.isRotating,
        ) {
          Text(stringResource(R.string.links_cancel))
        }
      },
    )
  }

  uiState.revokeTarget?.let { target ->
    val isCurrentSessionToken = target.id == session.principal?.id
    AlertDialog(
      onDismissRequest = { if (!uiState.isRevoking) viewModel.cancelRevoke() },
      title = { Text("Revoke Token \"${target.name}\"?") },
      text = {
        Text(
          if (isCurrentSessionToken) {
            "Warning: This is your currently active session token. Revoking it will immediately sign you out."
          } else {
            "Any clients or scripts using this token (${target.preview}) will lose API access."
          },
        )
      },
      confirmButton = {
        Button(
          onClick = { viewModel.confirmRevoke() },
          enabled = !uiState.isRevoking,
          colors = ButtonDefaults.buttonColors(
            containerColor = semantic.dangerText,
            contentColor = MaterialTheme.colorScheme.onError,
          ),
          modifier = Modifier.testTag("confirm_revoke_token_button"),
        ) {
          Text(stringResource(R.string.settings_revoke))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { viewModel.cancelRevoke() },
          enabled = !uiState.isRevoking,
        ) {
          Text(stringResource(R.string.links_cancel))
        }
      },
    )
  }

  if (uiState.showRevokeAllConfirm) {
    AlertDialog(
      onDismissRequest = { if (!uiState.isRevokingAll) viewModel.cancelRevokeAll() },
      title = { Text("Revoke All Custom Tokens?") },
      text = {
        Text(
          "This permanently revokes all custom API tokens stored in Cloudflare KV (up to 500 per call). The Initial Token and master API_KEY secret are unaffected.",
        )
      },
      confirmButton = {
        Button(
          onClick = { viewModel.confirmRevokeAll() },
          enabled = !uiState.isRevokingAll,
          colors = ButtonDefaults.buttonColors(
            containerColor = semantic.dangerText,
            contentColor = MaterialTheme.colorScheme.onError,
          ),
          modifier = Modifier.testTag("confirm_revoke_all_button"),
        ) {
          Text(if (uiState.isRevokingAll) "Revoking…" else stringResource(R.string.settings_revoke_all_custom))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { viewModel.cancelRevokeAll() },
          enabled = !uiState.isRevokingAll,
        ) {
          Text(stringResource(R.string.links_cancel))
        }
      },
    )
  }

  if (importState.isOpen) {
    ImportLinksDialog(
      state = importState,
      onDismiss = importViewModel::closeImportDialog,
      onConflictModeChange = importViewModel::setImportConflictMode,
      onFilePick = importViewModel::onFilePicked,
      onToggleCustomizeV1 = importViewModel::toggleCustomizeV1Mapping,
      onSelectJsonArrayPath = importViewModel::selectJsonArrayPath,
      onCsvOptionsChange = importViewModel::updateCsvOptions,
      onFieldModeChange = importViewModel::updateFieldMode,
      onSourceFieldChange = importViewModel::updateSourceField,
      onConstantChange = importViewModel::updateConstantValue,
      onStartImport = importViewModel::startImport,
      onCancelImport = importViewModel::cancelImport,
      onRetryFailedRows = importViewModel::retryFailedImport,
      onSlashDateOrderChange = importViewModel::setSlashDateOrder,
      onRetryResume = importViewModel::resumePendingImport,
    )
  }

  if (showZeroTrustEditDialog) {
    // Drafts survive rotation (§5.3). The secret stays in the composable and reaches the ViewModel on save.
    var cfId by rememberSaveable { mutableStateOf(session.config.cfAccessClientId) }
    val cfSecret = rememberTextFieldState(session.config.cfAccessClientSecret)
    AlertDialog(
      onDismissRequest = { showZeroTrustEditDialog = false },
      title = { Text(stringResource(R.string.auth_zero_trust_title)) },
      text = {
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          OutlinedTextField(
            value = cfId,
            onValueChange = { cfId = it },
            label = { Text(stringResource(R.string.auth_cf_client_id)) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
            modifier = Modifier.fillMaxWidth(),
          )
          OutlinedSecureTextField(
            state = cfSecret,
            label = { Text(stringResource(R.string.auth_cf_client_secret)) },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
            modifier = Modifier
              .fillMaxWidth()
              .maskSecretSemantics(cfSecret)
              .testTag("settings_cf_client_secret_input"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.saveZeroTrustHeaders(cfId, cfSecret.text.toString())
            showZeroTrustEditDialog = false
          },
        ) {
          Text("Save")
        }
      },
      dismissButton = {
        TextButton(onClick = { showZeroTrustEditDialog = false }) {
          Text(stringResource(R.string.links_cancel))
        }
      },
    )
  }
}

@Composable
private fun SessionDetailRow(label: String, value: String, mono: Boolean = false) {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodyMedium.let {
        if (mono) it.copy(fontFamily = MonoFontFamily) else it
      },
    )
  }
}

@Composable
private fun CreateTokenDialog(
  isSubmitting: Boolean,
  error: String?,
  onDismiss: () -> Unit,
  onCreate: (name: String, expiresAtIso: String?) -> Unit,
) {
  val semantic = LocalSemanticColors.current
  var name by rememberSaveable { mutableStateOf("") }
  var expiryOption by rememberSaveable { mutableStateOf<Int?>(null) } // null = never, else days

  AlertDialog(
    onDismissRequest = { if (!isSubmitting) onDismiss() },
    title = { Text(stringResource(R.string.settings_create_token)) },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        if (!error.isNullOrBlank()) {
          Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = semantic.dangerText,
          )
        }
        OutlinedTextField(
          value = name,
          onValueChange = { if (it.length <= 64) name = it },
          label = { Text("Token Name") },
          placeholder = { Text("e.g. Android Pixel") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("create_token_name_input"),
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("Expiration", style = MaterialTheme.typography.labelLarge)
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            listOf(null to "Never", 7 to "7d", 30 to "30d", 90 to "90d").forEach { (days, label) ->
              FilterChip(
                selected = expiryOption == days,
                onClick = { expiryOption = days },
                label = { Text(label) },
              )
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val exp = expiryOption?.let { days ->
            DateUtils.formatIsoUtc(System.currentTimeMillis() + days * 86_400_000L)
          }
          onCreate(name, exp)
        },
        enabled = !isSubmitting && name.isNotBlank(),
        modifier = Modifier.testTag("confirm_create_token_button"),
      ) {
        Text("Create")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !isSubmitting) {
        Text(stringResource(R.string.links_cancel))
      }
    },
  )
}

@Composable
private fun PrincipalNotVerifiedRow(connectivityError: String?, isReverifying: Boolean, onReverify: () -> Unit) {
  val semantic = LocalSemanticColors.current
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("settings_principal_unverified"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = "Not verified",
        style = MaterialTheme.typography.bodyMedium,
        color = semantic.warningText,
      )
      if (!connectivityError.isNullOrBlank()) {
        Text(
          text = connectivityError,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    OutlinedButton(
      onClick = onReverify,
      enabled = !isReverifying,
      modifier = Modifier.testTag("settings_reverify_button"),
    ) {
      if (isReverifying) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(6.dp))
      }
      Text("Re-verify")
    }
  }
}

/** D23: an import interrupted by an automatic session end, on this server. Never resumed without the user. */
@Composable
private fun ResumeImportCard(prompt: ResumePrompt, enabled: Boolean, onResume: () -> Unit, onDiscard: () -> Unit) {
  val semantic = LocalSemanticColors.current
  Card(
    colors = CardDefaults.cardColors(containerColor = semantic.warningBg),
    border = BorderStroke(1.dp, semantic.warningBorder),
    shape = MaterialTheme.shapes.large,
    modifier = Modifier.testTag("import_resume_prompt"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = "Resume import (${prompt.processedCount} of ${prompt.totalCount} rows done)",
        style = MaterialTheme.typography.titleSmall,
        color = semantic.warningText,
      )
      Text(
        text = "Your session ended during an import. Resuming re-sends the remaining rows with the same slugs.",
        style = MaterialTheme.typography.bodySmall,
        color = semantic.warningText,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
          onClick = onResume,
          enabled = enabled,
          modifier = Modifier.testTag("import_resume_button"),
        ) {
          Text("Resume")
        }
        TextButton(
          onClick = onDiscard,
          enabled = enabled,
          modifier = Modifier.testTag("import_discard_button"),
        ) {
          Text("Discard")
        }
      }
    }
  }
}
