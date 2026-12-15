package com.flowstate.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.flowstate.app.data.repo.SettingsRepository
import com.flowstate.app.service.RuleEngineService
import com.flowstate.app.ui.builder.RuleBuilderScreen
import com.flowstate.app.ui.builder.RuleBuilderViewModel
import com.flowstate.app.ui.home.HomeScreen
import com.flowstate.app.ui.setup.SetupScreen
import com.flowstate.app.ui.simple.SimpleScreen
import com.flowstate.app.ui.templates.TemplatesScreen
import com.flowstate.app.ui.theme.FlowTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settings: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always-dark UI: force light status/nav icons even when the system theme is light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // The activity is in the foreground here, so starting the foreground service is always allowed.
        RuleEngineService.ensureRunning(this)
        setContent {
            val dynamicColor by settings.dynamicColor.collectAsStateWithLifecycle(initialValue = false)
            FlowTheme(dynamicColor = dynamicColor) { FlowStateNavHost() }
        }
    }
}

private const val SIMPLE_ROUTE = "simple"

/** The expert area, reached from "Untuk ahli" on the main screen. */
private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    HOME("home", "Rutinitas", Icons.Default.Home),
    TEMPLATES("templates", "Template", Icons.AutoMirrored.Filled.List),
    SETUP("setup", "Izin", Icons.Default.Settings),
}

private const val BUILDER_ROUTE = "builder?${RuleBuilderViewModel.ARG_RULE_ID}={${RuleBuilderViewModel.ARG_RULE_ID}}&${RuleBuilderViewModel.ARG_MODE}={${RuleBuilderViewModel.ARG_MODE}}"

@Composable
private fun FlowStateNavHost() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val showBar = Tab.entries.any { it.route == route }

    fun openTab(tab: Tab) = nav.navigate(tab.route) {
        popUpTo(Tab.HOME.route) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBar) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Tab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = { openTab(tab) },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = SIMPLE_ROUTE) {
            composable(SIMPLE_ROUTE) {
                SimpleScreen(onOpenExpert = { nav.navigate(Tab.HOME.route) { launchSingleTop = true } }, contentPadding = padding)
            }
            composable(Tab.HOME.route) {
                HomeScreen(
                    onBack = { nav.popBackStack(SIMPLE_ROUTE, inclusive = false) },
                    onCreateRule = { mode -> nav.navigate("builder?${RuleBuilderViewModel.ARG_RULE_ID}=0&${RuleBuilderViewModel.ARG_MODE}=${mode.name}") },
                    onEditRule = { rule -> nav.navigate("builder?${RuleBuilderViewModel.ARG_RULE_ID}=${rule.id}&${RuleBuilderViewModel.ARG_MODE}=${rule.mode.name}") },
                    onOpenTemplates = { openTab(Tab.TEMPLATES) },
                    contentPadding = padding,
                )
            }
            composable(Tab.TEMPLATES.route) {
                TemplatesScreen(onFixPermissions = { openTab(Tab.SETUP) }, contentPadding = padding)
            }
            composable(Tab.SETUP.route) { SetupScreen(contentPadding = padding) }
            composable(
                BUILDER_ROUTE,
                arguments = listOf(
                    navArgument(RuleBuilderViewModel.ARG_RULE_ID) { type = NavType.LongType; defaultValue = 0L },
                    navArgument(RuleBuilderViewModel.ARG_MODE) { type = NavType.StringType; defaultValue = "BASIC" },
                ),
            ) {
                RuleBuilderScreen(onBack = { nav.popBackStack() })
            }
        }
    }
}

