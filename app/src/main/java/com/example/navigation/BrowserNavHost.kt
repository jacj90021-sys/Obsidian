package com.example.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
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

@Composable
fun BrowserNavHost(
  navController: NavHostController,
  viewModel: BrowserViewModel,
) {
  NavHost(
    navController = navController,
    startDestination = BrowserRoute,
    enterTransition = {
      slideIntoContainer(
        AnimatedContentTransitionScope.SlideDirection.Start,
        animationSpec = tween(220),
      ) + fadeIn(animationSpec = tween(180))
    },
    exitTransition = {
      slideOutOfContainer(
        AnimatedContentTransitionScope.SlideDirection.Start,
        animationSpec = tween(220),
      ) + fadeOut(animationSpec = tween(150))
    },
    popEnterTransition = {
      slideIntoContainer(
        AnimatedContentTransitionScope.SlideDirection.End,
        animationSpec = tween(220),
      ) + fadeIn(animationSpec = tween(180))
    },
    popExitTransition = {
      slideOutOfContainer(
        AnimatedContentTransitionScope.SlideDirection.End,
        animationSpec = tween(220),
      ) + fadeOut(animationSpec = tween(150))
    },
  ) {
    composable<BrowserRoute> {
      BrowserScreen(
        viewModel = viewModel,
        onNavigateToTabs = { navController.navigate(TabsRoute) },
        onNavigateToBookmarks = { navController.navigate(BookmarksRoute) },
        onNavigateToHistory = { navController.navigate(HistoryRoute) },
        onNavigateToDownloads = { navController.navigate(DownloadsRoute) },
        onNavigateToSettings = { navController.navigate(SettingsRoute) },
        onNavigateToAdBlockSettings = { navController.navigate(AdBlockSettingsRoute) },
        onNavigateToDataClearingSettings = { navController.navigate(DataClearingSettingsRoute) },
      )
    }

    composable<TabsRoute> {
      TabsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
      )
    }

    composable<BookmarksRoute> {
      BookmarksScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
      )
    }

    composable<HistoryRoute> {
      HistoryScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
      )
    }

    composable<DownloadsRoute> {
      DownloadsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
      )
    }

    composable<SettingsRoute> {
      SettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
        onNavigateToCategory = { category -> navController.navigate(SettingsCategoryRoute(category.id)) },
        onNavigateToAdBlockSettings = { navController.navigate(AdBlockSettingsRoute) },
        onNavigateToFilterLists = { navController.navigate(FilterListsRoute) },
        onNavigateToDataClearingSettings = { navController.navigate(DataClearingSettingsRoute) },
        onNavigateToAutomaticDataClearing = { navController.navigate(AutomaticDataClearingRoute) },
        onNavigateToDownloads = { navController.navigate(DownloadsRoute) },
      )
    }

    composable<SettingsCategoryRoute> { backStackEntry ->
      val route = backStackEntry.toRoute<SettingsCategoryRoute>()
      SettingsCategoryScreen(
        category = SettingsCategory.fromId(route.categoryId),
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
        onBurnCompleted = { navController.popBackStack(BrowserRoute, inclusive = false) },
        onNavigateToAdBlockSettings = { navController.navigate(AdBlockSettingsRoute) },
        onNavigateToFilterLists = { navController.navigate(FilterListsRoute) },
        onNavigateToDataClearingSettings = { navController.navigate(DataClearingSettingsRoute) },
        onNavigateToAutomaticDataClearing = { navController.navigate(AutomaticDataClearingRoute) },
        onNavigateToDownloads = { navController.navigate(DownloadsRoute) },
      )
    }

    composable<DataClearingSettingsRoute> {
      DataClearingSettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
        onNavigateToAutomaticDataClearing = { navController.navigate(AutomaticDataClearingRoute) },
      )
    }

    composable<AutomaticDataClearingRoute> {
      AutomaticDataClearingSettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
      )
    }

    composable<AdBlockSettingsRoute> {
      AdBlockSettingsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
        onNavigateToFilterLists = { navController.navigate(FilterListsRoute) },
      )
    }

    composable<FilterListsRoute> {
      FilterListsScreen(
        viewModel = viewModel,
        onNavigateBack = { navController.popBackStack() },
      )
    }
  }
}
