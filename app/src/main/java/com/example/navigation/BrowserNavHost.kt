package com.example.navigation

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.example.ui.AdBlockSettingsScreen
import com.example.ui.AutomaticDataClearingSettingsScreen
import com.example.ui.BookmarksScreen
import com.example.ui.BrowserScreen
import com.example.ui.BrowserViewModel
import com.example.ui.DataClearingSettingsScreen
import com.example.ui.DownloadsScreen
import com.example.ui.FilterListsScreen
import com.example.ui.HistoryScreen
import com.example.ui.SettingsCategory
import com.example.ui.SettingsCategoryScreen
import com.example.ui.SettingsScreen
import com.example.ui.TabsScreen
import kotlinx.serialization.Serializable

@Serializable data object BrowserRoute
@Serializable data object TabsRoute
@Serializable data object BookmarksRoute
@Serializable data object HistoryRoute
@Serializable data object DownloadsRoute
@Serializable data object SettingsRoute
@Serializable data class SettingsCategoryRoute(val categoryId: String)
@Serializable data object AdBlockSettingsRoute
@Serializable data object FilterListsRoute
@Serializable data object DataClearingSettingsRoute
@Serializable data object AutomaticDataClearingRoute

private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
private const val NAV_ENTER_MS = 220
private const val NAV_EXIT_MS = 160
private const val TABS_ENTER_MS = 190
private const val TABS_EXIT_MS = 140

private fun NavHostController.safeNavigate(fromEntry: NavBackStackEntry, route: Any) {
  if (
    fromEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
      currentBackStackEntry?.id == fromEntry.id
  ) {
    navigate(route)
  }
}

private fun NavHostController.safePopBackStack(fromEntry: NavBackStackEntry) {
  if (
    fromEntry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
      currentBackStackEntry?.id == fromEntry.id &&
      previousBackStackEntry != null
  ) {
    popBackStack()
  }
}

@Composable
fun BrowserNavHost(
  navController: NavHostController,
  viewModel: BrowserViewModel,
) {
  NavHost(
    navController = navController,
    startDestination = BrowserRoute,
    enterTransition = {
      slideInHorizontally(
        initialOffsetX = { (it * 0.18f).toInt() },
        animationSpec = tween(NAV_ENTER_MS, easing = EmphasizedDecelerate),
      ) + fadeIn(animationSpec = tween(NAV_ENTER_MS, easing = EmphasizedDecelerate))
    },
    exitTransition = {
      slideOutHorizontally(
        targetOffsetX = { -(it * 0.08f).toInt() },
        animationSpec = tween(NAV_EXIT_MS, easing = FastOutLinearInEasing),
      ) + fadeOut(animationSpec = tween(NAV_EXIT_MS, easing = FastOutLinearInEasing))
    },
    popEnterTransition = {
      slideInHorizontally(
        initialOffsetX = { -(it * 0.08f).toInt() },
        animationSpec = tween(NAV_ENTER_MS, easing = EmphasizedDecelerate),
      ) + fadeIn(animationSpec = tween(NAV_ENTER_MS, easing = EmphasizedDecelerate))
    },
    popExitTransition = {
      slideOutHorizontally(
        targetOffsetX = { (it * 0.18f).toInt() },
        animationSpec = tween(NAV_EXIT_MS, easing = FastOutLinearInEasing),
      ) + fadeOut(animationSpec = tween(NAV_EXIT_MS, easing = FastOutLinearInEasing))
    },
  ) {
    composable<BrowserRoute>(
      exitTransition = {
        if (targetState.destination.hasRoute<TabsRoute>()) {
          fadeOut(animationSpec = tween(TABS_EXIT_MS, easing = FastOutLinearInEasing)) +
            scaleOut(
              targetScale = 0.96f,
              animationSpec = tween(TABS_EXIT_MS, easing = FastOutLinearInEasing),
            )
        } else {
          fadeOut(animationSpec = tween(NAV_EXIT_MS, easing = FastOutLinearInEasing))
        }
      },
      popEnterTransition = {
        if (initialState.destination.hasRoute<TabsRoute>()) {
          fadeIn(animationSpec = tween(TABS_ENTER_MS, easing = EmphasizedDecelerate)) +
            scaleIn(
              initialScale = 0.96f,
              animationSpec = tween(TABS_ENTER_MS, easing = EmphasizedDecelerate),
            )
        } else {
          fadeIn(animationSpec = tween(NAV_ENTER_MS, easing = EmphasizedDecelerate))
        }
      },
    ) { entry ->
      BrowserScreen(
        viewModel = viewModel,
        onNavigateToTabs = { navController.safeNavigate(entry, TabsRoute) },
        onNavigateToBookmarks = { navController.safeNavigate(entry, BookmarksRoute) },
        onNavigateToHistory = { navController.safeNavigate(entry, HistoryRoute) },
        onNavigateToDownloads = { navController.safeNavigate(entry, DownloadsRoute) },
        onNavigateToSettings = { navController.safeNavigate(entry, SettingsRoute) },
        onNavigateToAdBlockSettings = { navController.safeNavigate(entry, AdBlockSettingsRoute) },
        onNavigateToDataClearingSettings = {
          navController.safeNavigate(entry, DataClearingSettingsRoute)
        },
      )
    }

    composable<TabsRoute>(
      enterTransition = {
        fadeIn(animationSpec = tween(TABS_ENTER_MS, easing = EmphasizedDecelerate)) +
          scaleIn(
            initialScale = 0.94f,
            animationSpec = tween(TABS_ENTER_MS, easing = EmphasizedDecelerate),
          )
      },
      exitTransition = {
        fadeOut(animationSpec = tween(TABS_EXIT_MS, easing = FastOutLinearInEasing)) +
          scaleOut(
            targetScale = 0.94f,
            animationSpec = tween(TABS_EXIT_MS, easing = FastOutLinearInEasing),
          )
      },
      popEnterTransition = {
        fadeIn(animationSpec = tween(TABS_ENTER_MS, easing = EmphasizedDecelerate)) +
          scaleIn(
            initialScale = 0.94f,
            animationSpec = tween(TABS_ENTER_MS, easing = EmphasizedDecelerate),
          )
      },
      popExitTransition = {
        fadeOut(animationSpec = tween(TABS_EXIT_MS, easing = FastOutLinearInEasing)) +
          scaleOut(
            targetScale = 0.94f,
            animationSpec = tween(TABS_EXIT_MS, easing = FastOutLinearInEasing),
          )
      },
    ) { entry ->
      TabsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
      )
    }

    composable<BookmarksRoute> { entry ->
      BookmarksScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
      )
    }

    composable<HistoryRoute> { entry ->
      HistoryScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
      )
    }

    composable<DownloadsRoute> { entry ->
      DownloadsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
      )
    }

    composable<SettingsRoute> { entry ->
      SettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
        onNavigateToCategory = { category ->
          navController.safeNavigate(entry, SettingsCategoryRoute(category.id))
        },
        onNavigateToAdBlockSettings = { navController.safeNavigate(entry, AdBlockSettingsRoute) },
        onNavigateToFilterLists = { navController.safeNavigate(entry, FilterListsRoute) },
        onNavigateToDataClearingSettings = {
          navController.safeNavigate(entry, DataClearingSettingsRoute)
        },
        onNavigateToAutomaticDataClearing = {
          navController.safeNavigate(entry, AutomaticDataClearingRoute)
        },
        onNavigateToDownloads = { navController.safeNavigate(entry, DownloadsRoute) },
      )
    }

    composable<SettingsCategoryRoute> { backStackEntry ->
      val route = backStackEntry.toRoute<SettingsCategoryRoute>()
      SettingsCategoryScreen(
        category = SettingsCategory.fromId(route.categoryId),
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(backStackEntry) },
        onBurnCompleted = { navController.popBackStack(BrowserRoute, inclusive = false) },
        onNavigateToAdBlockSettings = {
          navController.safeNavigate(backStackEntry, AdBlockSettingsRoute)
        },
        onNavigateToFilterLists = { navController.safeNavigate(backStackEntry, FilterListsRoute) },
        onNavigateToDataClearingSettings = {
          navController.safeNavigate(backStackEntry, DataClearingSettingsRoute)
        },
        onNavigateToAutomaticDataClearing = {
          navController.safeNavigate(backStackEntry, AutomaticDataClearingRoute)
        },
        onNavigateToDownloads = { navController.safeNavigate(backStackEntry, DownloadsRoute) },
      )
    }

    composable<DataClearingSettingsRoute> { entry ->
      DataClearingSettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
        onNavigateToAutomaticDataClearing = {
          navController.safeNavigate(entry, AutomaticDataClearingRoute)
        },
      )
    }

    composable<AutomaticDataClearingRoute> { entry ->
      AutomaticDataClearingSettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
      )
    }

    composable<AdBlockSettingsRoute> { entry ->
      AdBlockSettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
        onNavigateToFilterLists = { navController.safeNavigate(entry, FilterListsRoute) },
      )
    }

    composable<FilterListsRoute> { entry ->
      FilterListsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.safePopBackStack(entry) },
      )
    }
  }
}
