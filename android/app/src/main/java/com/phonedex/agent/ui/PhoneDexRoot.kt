package com.phonedex.agent.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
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
import com.phonedex.agent.ui.screens.HairlineDivider
import com.phonedex.agent.ui.screens.LiveSessionScreen
import com.phonedex.agent.ui.screens.PermissionsScreen
import com.phonedex.agent.ui.screens.SecuritySettingsScreen
import com.phonedex.agent.ui.screens.SettingsHubScreen
import com.phonedex.agent.ui.screens.WakeWordConfigScreen
import com.phonedex.agent.ui.theme.CapsLabelStyle
import com.phonedex.agent.ui.theme.LocalReducedMotion
import com.phonedex.agent.ui.theme.PhoneDexTheme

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
    val colors = PhoneDexTheme.colors
    val reducedMotion = LocalReducedMotion.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.HOME
    val showBottomBar = bottomTabs.any { it.route == currentRoute }

    fun switchTab(route: String) {
        if (route == currentRoute) return
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun exitLive() {
        navController.navigate(Routes.HOME) {
            popUpTo(Routes.HOME) { inclusive = false }
            launchSingleTop = true
        }
    }

    Scaffold(
        containerColor = colors.background,
        bottomBar = {
            if (showBottomBar) {
                PhoneDexBottomBar(
                    currentRoute = currentRoute,
                    onSelect = ::switchTab
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(innerPadding),
            enterTransition = {
                if (reducedMotion) EnterTransition.None else fadeIn(tween(160))
            },
            exitTransition = {
                if (reducedMotion) ExitTransition.None else fadeOut(tween(120))
            }
        ) {
            composable(Routes.HOME) {
                HomeScreen(
                    state = state,
                    onOpenLive = { switchTab(Routes.LIVE) },
                    onStartLiveSession = {
                        viewModel.startLiveSession(withVoice = true)
                        switchTab(Routes.LIVE)
                    },
                    onOpenPermissions = { navController.navigate(Routes.PERMISSIONS) },
                    onOpenGeminiConfig = { navController.navigate(Routes.GEMINI) },
                    onOpenSettings = { switchTab(Routes.SETTINGS) },
                    onOpenHistory = { switchTab(Routes.HISTORY) },
                    onOpenWakeWordConfig = { navController.navigate(Routes.WAKE_WORD) }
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
                    onInterruptTask = { viewModel.interruptTask() },
                    onToggleWakeWord = {
                        if (state.session.wakeWordActive) viewModel.stopWakeWordListener()
                        else viewModel.startWakeWordListener()
                    },
                    onSendText = { viewModel.submitTextInstruction(it) },
                    onApprove = { id, approved -> viewModel.respondApproval(id, approved) },
                    onAnswerClarification = { viewModel.answerClarification(it) },
                    onOpenPermissions = { navController.navigate(Routes.PERMISSIONS) },
                    onOpenGeminiConfig = { navController.navigate(Routes.GEMINI) },
                    onExit = ::exitLive
                )
            }
            composable(Routes.HISTORY) {
                HistoryScreen(
                    conversations = state.savedConversations,
                    executions = state.savedExecutions,
                    onClear = { viewModel.clearConversations() },
                    onOpenLive = { switchTab(Routes.LIVE) }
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

@Composable
private fun PhoneDexBottomBar(
    currentRoute: String,
    onSelect: (String) -> Unit
) {
    val colors = PhoneDexTheme.colors
    Surface(
        color = colors.surface,
        contentColor = colors.textPrimary,
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            HairlineDivider()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 8.dp)
            ) {
                bottomTabs.forEach { tab ->
                    val selected = currentRoute == tab.route
                    val tint = if (selected) colors.accent else colors.textSecondary
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .selectable(
                                selected = selected,
                                role = Role.Tab,
                                onClick = { onSelect(tab.route) }
                            )
                    ) {
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = Modifier.width(32.dp).height(22.dp)
                        ) {
                            if (selected) {
                                Box(
                                    modifier = Modifier
                                        .width(16.dp)
                                        .height(2.dp)
                                        .background(colors.accent, RoundedCornerShape(1.dp))
                                )
                            }
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .width(19.dp)
                                    .height(19.dp)
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = tab.label.uppercase(),
                            style = CapsLabelStyle,
                            color = tint
                        )
                    }
                }
            }
        }
    }
}
