package me.azraftaohid.redirect.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable
import me.azraftaohid.redirect.R
import me.azraftaohid.redirect.data.repository.RedirectRepository
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.domain.util.SharedPayload
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.ui.components.AccessExpiredBanner
import me.azraftaohid.redirect.ui.components.AppBrandHeader
import me.azraftaohid.redirect.ui.components.KvGraceWarningBanner
import me.azraftaohid.redirect.ui.screens.auth.AuthScreen
import me.azraftaohid.redirect.ui.screens.auth.AuthViewModel
import me.azraftaohid.redirect.ui.screens.dashboard.DashboardScreen
import me.azraftaohid.redirect.ui.screens.dashboard.DashboardViewModel
import me.azraftaohid.redirect.ui.screens.settings.SettingsScreen
import me.azraftaohid.redirect.ui.screens.settings.SettingsViewModel
import me.azraftaohid.redirect.ui.screens.share.ShareScreen
import me.azraftaohid.redirect.ui.screens.share.ShareViewModel
import me.azraftaohid.redirect.ui.screens.stats.LinkStatsScreen
import me.azraftaohid.redirect.ui.screens.stats.LinkStatsViewModel
import me.azraftaohid.redirect.ui.theme.MonoFontFamily

@Serializable
data object LinksRoute

@Serializable
data object ShareRoute

@Serializable
data object SettingsRoute

@Serializable
data class StatsRoute(val linkId: String)

/**
 * App root. Everything below the auth gate resolves ViewModels from the current session's store, which
 * [AppViewModel] replaces (and clears) whenever the session epoch changes.
 *
 * [repository] is temporary: only [SettingsScreen] still takes it.
 */
@Composable
fun RedirectApp(
  viewModelFactory: ViewModelProvider.Factory,
  repository: RedirectRepository,
  pendingShare: SharedPayload?,
  onConsumePendingShare: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val appViewModel: AppViewModel = viewModel(factory = viewModelFactory)
  val uiState by appViewModel.uiState.collectAsStateWithLifecycle()

  key(uiState.sessionScope) {
    CompositionLocalProvider(LocalViewModelStoreOwner provides uiState.sessionScope) {
      SessionContent(
        session = uiState.session,
        viewModelFactory = viewModelFactory,
        repository = repository,
        appViewModel = appViewModel,
        pendingShare = pendingShare,
        onConsumePendingShare = onConsumePendingShare,
        modifier = modifier,
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionContent(
  session: SessionState,
  viewModelFactory: ViewModelProvider.Factory,
  repository: RedirectRepository,
  appViewModel: AppViewModel,
  pendingShare: SharedPayload?,
  onConsumePendingShare: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (session.isBootstrapping) {
    Box(
      modifier = modifier
        .fillMaxSize()
        .safeDrawingPadding(),
      contentAlignment = Alignment.Center,
    ) {
      CircularProgressIndicator()
    }
  } else if (!session.isAuthenticated) {
    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
      AuthScreen(
        viewModel = viewModel<AuthViewModel>(factory = viewModelFactory),
        modifier = Modifier
          .padding(innerPadding)
          .consumeWindowInsets(innerPadding),
      )
    }
  } else {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val dashboardVm: DashboardViewModel = viewModel(factory = viewModelFactory)
    val shareVm: ShareViewModel = viewModel(factory = viewModelFactory)
    val settingsVm: SettingsViewModel = viewModel(factory = viewModelFactory)

    val currentOnConsumePendingShare by rememberUpdatedState(onConsumePendingShare)
    LaunchedEffect(pendingShare) {
      if (pendingShare != null) {
        shareVm.applyIncomingShare(pendingShare)
        navController.navigate(ShareRoute) {
          popUpTo(navController.graph.findStartDestination().id) { saveState = true }
          launchSingleTop = true
          restoreState = true
        }
        currentOnConsumePendingShare()
      }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val isOnStats = currentDestination?.hasRoute<StatsRoute>() == true

    val navigateToTab: (Any) -> Unit = { route ->
      navController.navigate(route) {
        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
      }
    }

    val serverHostLabel = remember(session.config.baseUrl) {
      ValidationUtils.extractHostname(session.config.baseUrl) ?: session.config.baseUrl
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
      val useRail = maxWidth >= 600.dp

      Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
          if (!isOnStats) {
            TopAppBar(
              title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  AppBrandHeader()
                  if (serverHostLabel.isNotBlank()) {
                    Text(
                      text = "  ·  $serverHostLabel",
                      style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              },
              colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
              ),
            )
          }
        },
        bottomBar = {
          if (!useRail && !isOnStats) {
            NavigationBar(
              containerColor = MaterialTheme.colorScheme.surface,
            ) {
              NavigationBarItem(
                selected = currentDestination?.hasRoute<LinksRoute>() == true,
                onClick = { navigateToTab(LinksRoute) },
                icon = {
                  Icon(
                    imageVector = if (currentDestination?.hasRoute<LinksRoute>() == true) {
                      Icons.Filled.Link
                    } else {
                      Icons.Outlined.Link
                    },
                    contentDescription = stringResource(R.string.nav_links),
                  )
                },
                label = { Text(stringResource(R.string.nav_links)) },
                modifier = Modifier.testTag("nav_tab_links"),
              )
              NavigationBarItem(
                selected = currentDestination?.hasRoute<ShareRoute>() == true,
                onClick = { navigateToTab(ShareRoute) },
                icon = {
                  Icon(
                    imageVector = if (currentDestination?.hasRoute<ShareRoute>() == true) {
                      Icons.Filled.Share
                    } else {
                      Icons.Outlined.Share
                    },
                    contentDescription = stringResource(R.string.nav_share),
                  )
                },
                label = { Text(stringResource(R.string.nav_share)) },
                modifier = Modifier.testTag("nav_tab_share"),
              )
              NavigationBarItem(
                selected = currentDestination?.hasRoute<SettingsRoute>() == true,
                onClick = { navigateToTab(SettingsRoute) },
                icon = {
                  Icon(
                    imageVector = if (currentDestination?.hasRoute<SettingsRoute>() == true) {
                      Icons.Filled.Settings
                    } else {
                      Icons.Outlined.Settings
                    },
                    contentDescription = stringResource(R.string.nav_settings),
                  )
                },
                label = { Text(stringResource(R.string.nav_settings)) },
                modifier = Modifier.testTag("nav_tab_settings"),
              )
            }
          }
        },
      ) { innerPadding ->
        Row(
          modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .consumeWindowInsets(innerPadding),
        ) {
          if (useRail && !isOnStats) {
            NavigationRail(
              modifier = Modifier.fillMaxHeight(),
              containerColor = MaterialTheme.colorScheme.surface,
            ) {
              NavigationRailItem(
                selected = currentDestination?.hasRoute<LinksRoute>() == true,
                onClick = { navigateToTab(LinksRoute) },
                icon = { Icon(Icons.Filled.Link, contentDescription = stringResource(R.string.nav_links)) },
                label = { Text(stringResource(R.string.nav_links)) },
              )
              NavigationRailItem(
                selected = currentDestination?.hasRoute<ShareRoute>() == true,
                onClick = { navigateToTab(ShareRoute) },
                icon = { Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.nav_share)) },
                label = { Text(stringResource(R.string.nav_share)) },
              )
              NavigationRailItem(
                selected = currentDestination?.hasRoute<SettingsRoute>() == true,
                onClick = { navigateToTab(SettingsRoute) },
                icon = { Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.nav_settings)) },
                label = { Text(stringResource(R.string.nav_settings)) },
              )
            }
          }

          Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            if (session.accessExpired) {
              AccessExpiredBanner(
                onReconnect = { navigateToTab(SettingsRoute) },
                onDismiss = appViewModel::dismissAccessBanner,
                modifier = Modifier
                  .widthIn(max = 840.dp)
                  .padding(horizontal = 16.dp, vertical = 6.dp),
              )
            }
            session.kvPropagationWarning?.let { warning ->
              KvGraceWarningBanner(
                message = warning,
                onDismiss = appViewModel::dismissKvWarning,
                modifier = Modifier
                  .widthIn(max = 840.dp)
                  .padding(horizontal = 16.dp, vertical = 6.dp),
              )
            }

            Box(
              modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp),
            ) {
              NavHost(
                navController = navController,
                startDestination = LinksRoute,
                modifier = Modifier.fillMaxSize(),
              ) {
                composable<LinksRoute> {
                  DashboardScreen(
                    viewModel = dashboardVm,
                    serverBaseUrl = session.config.baseUrl,
                    snackbarHostState = snackbarHostState,
                    onNavigateToStats = { linkId -> navController.navigate(StatsRoute(linkId)) },
                  )
                }
                composable<ShareRoute> {
                  ShareScreen(
                    viewModel = shareVm,
                    serverBaseUrl = session.config.baseUrl,
                    snackbarHostState = snackbarHostState,
                    onNavigateToStats = { linkId -> navController.navigate(StatsRoute(linkId)) },
                  )
                }
                composable<SettingsRoute> {
                  SettingsScreen(
                    viewModel = settingsVm,
                    session = session,
                    repository = repository,
                    snackbarHostState = snackbarHostState,
                  )
                }
                composable<StatsRoute> {
                  // Scoped to the back stack entry, whose store lives inside the session store.
                  val statsVm: LinkStatsViewModel = viewModel(factory = viewModelFactory)
                  LinkStatsScreen(
                    viewModel = statsVm,
                    serverBaseUrl = session.config.baseUrl,
                    snackbarHostState = snackbarHostState,
                    onBack = { navController.popBackStack() },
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
