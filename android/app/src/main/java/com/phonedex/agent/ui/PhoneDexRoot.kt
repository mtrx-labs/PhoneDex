package com.phonedex.agent.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.phonedex.agent.ui.screens.AgentSettingsScreen
import com.phonedex.agent.ui.screens.DiagnosticsScreen
import com.phonedex.agent.ui.screens.ExecutionHistoryScreen
import com.phonedex.agent.ui.screens.GeminiConfigScreen
import com.phonedex.agent.ui.screens.HistoryScreen
import com.phonedex.agent.ui.screens.HomeScreen
import com.phonedex.agent.ui.screens.LiveSessionScreen
import com.phonedex.agent.ui.screens.PermissionsScreen
import com.phonedex.agent.ui.screens.SecuritySettingsScreen
import com.phonedex.agent.ui.screens.SettingsHubScreen
import com.phonedex.agent.ui.screens.WakeWordConfigScreen
import com.phonedex.agent.ui.theme.PhoneDexColors

object Routes {
    const val HOME = "home"
    const val LIVE = "live"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val GEMINI = "settings/gemini"
    const val WAKE_WORD = "settings/wake_word"
    const val PERMISSIONS = "settings/permissions"
    const val AGENT = "settings/agent"
    const val SECURITY = "settings/security"
    const val EXECUTIONS = "settings/executions"
    const val DIAGNOSTICS = "settings/diagnostics"
}

private data class BottomTab(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val bottomTabs = listOf(
    BottomTab(Routes.HOME, "Home", Icons.Rounded.Home),
    BottomTab(Routes.LIVE, "Live", Icons.Rounded.Mic),
    BottomTab(Routes.HISTORY, "History", Icons.Rounded.History),
    BottomTab(Routes.SETTINGS, "Settings", Icons.Rounded.Settings)
)

@Composable
fun PhoneDexRoot(
    state: MainUiState,
    viewModel: MainViewModel,
    onRequestRuntimePermissions: () -> Unit
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.HOME
    val showBottomBar = bottomTabs.any { it.route == currentRoute }

    Scaffold(
        containerColor = PhoneDexColors.Obsidian,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(
                    containerColor = PhoneDexColors.SurfaceDark,
                    contentColor = PhoneDexColors.TextPrimary
                ) {
                    bottomTabs.forEach { tab ->
                        val selected = currentRoute == tab.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                if (!selected) {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = PhoneDexColors.Obsidian,
                                selectedTextColor = PhoneDexColors.SkyAccent,
                                indicatorColor = PhoneDexColors.SkyAccent,
                                unselectedIconColor = PhoneDexColors.TextSecondary,
                                unselectedTextColor = PhoneDexColors.TextSecondary
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Routes.HOME) {
                HomeScreen(
                    state = state,
                    micLevelFlow = viewModel.micLevel,
                    onOpenLive = { navController.navigate(Routes.LIVE) { launchSingleTop = true } },
                    onStartLiveSession = {
                        viewModel.startLiveSession(withVoice = true)
                        navController.navigate(Routes.LIVE) { launchSingleTop = true }
                    },
                    onOpenPermissions = { navController.navigate(Routes.PERMISSIONS) },
                    onOpenGeminiConfig = { navController.navigate(Routes.GEMINI) },
                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                    onOpenHistory = { navController.navigate(Routes.HISTORY) }
                )
            }
            composable(Routes.LIVE) {
                LiveSessionScreen(
                    state = state,
                    micLevelFlow = viewModel.micLevel,
                    onStartLiveSession = { viewModel.startLiveSession(withVoice = true) },
                    onStopSession = { viewModel.stopSession() },
                    onPauseSession = { viewModel.pauseSession() },
                    onResumeSession = { viewModel.resumeSession() },
                    onToggleMute = { viewModel.toggleMute() },
                    onToggleWakeWord = {
                        if (state.session.wakeWordActive) viewModel.stopWakeWordListener()
                        else viewModel.startWakeWordListener()
                    },
                    onSendText = { viewModel.submitTextInstruction(it) },
                    onApprove = { id, approved -> viewModel.respondApproval(id, approved) },
                    onAnswerClarification = { viewModel.answerClarification(it) },
                    onOpenPermissions = { navController.navigate(Routes.PERMISSIONS) },
                    onOpenGeminiConfig = { navController.navigate(Routes.GEMINI) }
                )
            }
            composable(Routes.HISTORY) {
                HistoryScreen(
                    conversations = state.savedConversations,
                    onClear = { viewModel.clearConversations() },
                    onOpenLive = { navController.navigate(Routes.LIVE) { launchSingleTop = true } }
                )
            }
            composable(Routes.SETTINGS) {
                SettingsHubScreen(
                    state = state,
                    onOpenGemini = { navController.navigate(Routes.GEMINI) },
                    onOpenWakeWord = { navController.navigate(Routes.WAKE_WORD) },
                    onOpenPermissions = { navController.navigate(Routes.PERMISSIONS) },
                    onOpenAgent = { navController.navigate(Routes.AGENT) },
                    onOpenSecurity = { navController.navigate(Routes.SECURITY) },
                    onOpenExecutions = { navController.navigate(Routes.EXECUTIONS) },
                    onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) }
                )
            }
            composable(Routes.GEMINI) {
                GeminiConfigScreen(
                    state = state,
                    onSaveApiKey = { viewModel.saveApiKey(it) },
                    onUpdateSettings = { viewModel.updateGeminiSettings(it) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.WAKE_WORD) {
                WakeWordConfigScreen(
                    state = state,
                    onUpdateSettings = { viewModel.updateWakeWordSettings(it) },
                    onStartListener = { viewModel.startWakeWordListener() },
                    onStopListener = { viewModel.stopWakeWordListener() },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.PERMISSIONS) {
                PermissionsScreen(
                    state = state,
                    onRefresh = { viewModel.refreshCapabilities() },
                    onRequestRuntimePermissions = {
                        onRequestRuntimePermissions()
                        viewModel.refreshCapabilities()
                    },
                    onOpenAccessibility = { viewModel.openAccessibilitySettings() },
                    onOpenOverlay = { viewModel.openOverlaySettings() },
                    onOpenDnd = { viewModel.openDndPolicySettings() },
                    onRequestMediaProjection = { viewModel.requestMediaProjection() },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.AGENT) {
                AgentSettingsScreen(
                    state = state,
                    onUpdateSettings = { viewModel.updateAgentSettings(it) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.SECURITY) {
                SecuritySettingsScreen(
                    state = state,
                    onUpdatePolicy = { viewModel.updateSecurityPolicy(it) },
                    onOpenExecutions = { navController.navigate(Routes.EXECUTIONS) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.EXECUTIONS) {
                ExecutionHistoryScreen(
                    state = state,
                    onClear = { viewModel.clearExecutions() },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Routes.DIAGNOSTICS) {
                DiagnosticsScreen(
                    state = state,
                    micLevelFlow = viewModel.micLevel,
                    onRefresh = { viewModel.refreshCapabilities() },
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
