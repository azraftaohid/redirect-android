package me.azraftaohid.redirect.ui

import androidx.annotation.StringRes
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import me.azraftaohid.redirect.domain.model.SessionState
import me.azraftaohid.redirect.domain.util.SharedPayload
import me.azraftaohid.redirect.domain.util.ValidationUtils
import me.azraftaohid.redirect.ui.components.AccessExpiredBanner
import me.azraftaohid.redirect.ui.components.AppBrandHeader
import me.azraftaohid.redirect.ui.components.KvGraceWarningBanner
import me.azraftaohid.redirect.ui.components.RedirectSnackbarHost
import me.azraftaohid.redirect.ui.screens.auth.AuthScreen
import me.azraftaohid.redirect.ui.screens.auth.AuthViewModel
import me.azraftaohid.redirect.ui.screens.dashboard.DashboardScreen
import me.azraftaohid.redirect.ui.screens.dashboard.DashboardViewModel
import me.azraftaohid.redirect.ui.screens.settings.ImportViewModel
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
 */
@Composable
fun RedirectApp(
  viewModelFactory: ViewModelProvider.Factory,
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
    val snackbarHostState = remember { SnackbarHostState() }
    Scaffold(
      modifier = modifier.fillMaxSize(),
      snackbarHost = { RedirectSnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
      AuthScreen(
        viewModel = viewModel<AuthViewModel>(factory = viewModelFactory),
        snackbarHostState = snackbarHostState,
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
    val importVm: ImportViewModel = viewModel(factory = viewModelFactory)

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
    // A pending share leaves Links without showing it, so Links must not load for it.
    val isLinksVisible = currentDestination?.hasRoute<LinksRoute>() == true && pendingShare == null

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
        snackbarHost = { RedirectSnackbarHost(hostState = snackbarHostState) },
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
              NavTabs.forEach { tab ->
                val selected = currentDestination?.hasRoute(tab.route::class) == true
                NavigationBarItem(
                  selected = selected,
                  onClick = { navigateToTab(tab.route) },
                  icon = { NavTabIcon(tab, selected) },
                  label = { Text(stringResource(tab.labelRes)) },
                  modifier = Modifier.testTag(tab.testTag),
                )
              }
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
              NavTabs.forEach { tab ->
                val selected = currentDestination?.hasRoute(tab.route::class) == true
                NavigationRailItem(
                  selected = selected,
                  onClick = { navigateToTab(tab.route) },
                  icon = { NavTabIcon(tab, selected) },
                  label = { Text(stringResource(tab.labelRes)) },
                  modifier = Modifier.testTag(tab.testTag),
                )
              }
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
                .widthIn(max = 840.dp)
                .fillMaxSize(),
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
                    isVisible = isLinksVisible,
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
                    importViewModel = importVm,
                    session = session,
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

/** One top-level destination, shared by [NavigationBar] and [NavigationRail]. */
private data class NavTab(
  val route: Any,
  @param:StringRes val labelRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
)

private val NavTabs = listOf(
  NavTab(LinksRoute, R.string.nav_links, Icons.Filled.Link, Icons.Outlined.Link, "nav_tab_links"),
  NavTab(ShareRoute, R.string.nav_share, Icons.Filled.Share, Icons.Outlined.Share, "nav_tab_share"),
  NavTab(SettingsRoute, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings, "nav_tab_settings"),
)

@Composable
private fun NavTabIcon(tab: NavTab, selected: Boolean) {
  Icon(
    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
    contentDescription = stringResource(tab.labelRes),
  )
}
