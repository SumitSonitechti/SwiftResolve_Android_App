package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ai.configureAppCheck
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.QuickAssistHomeScreen
import com.example.ui.screens.SmartHumanHandoffScreen
import com.example.ui.screens.TroubleshooterModalSheet
import com.example.ui.theme.SwiftResolveTheme
import com.example.viewmodel.SupportViewModel

private const val ROUTE_HOME = "quick_assist_home"
private const val ROUTE_CHAT = "fast_resolution_chat"
private const val ROUTE_HANDOFF = "smart_human_handoff"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before UI or Firebase operations
        configureAppCheck(this, intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )

        setContent {
            SwiftResolveApp()
        }
    }
}

@Composable
fun SwiftResolveApp(
    viewModel: SupportViewModel = viewModel()
) {
    val isDarkMode by viewModel.isDarkMode.collectAsStateWithLifecycle()
    val tickets by viewModel.tickets.collectAsStateWithLifecycle()
    val activeTicketId by viewModel.activeTicketId.collectAsStateWithLifecycle()
    val homeSearchQuery by viewModel.homeSearchQuery.collectAsStateWithLifecycle()
    val chatDraft by viewModel.chatDraft.collectAsStateWithLifecycle()
    val chatAiState by viewModel.chatAiState.collectAsStateWithLifecycle()
    val handoffAiState by viewModel.handoffAiState.collectAsStateWithLifecycle()
    val troubleshooterState by viewModel.troubleshooterState.collectAsStateWithLifecycle()

    val activeTicket = tickets.firstOrNull { it.id == activeTicketId } ?: tickets.first()
    val navController = rememberNavController()

    SwiftResolveTheme(darkTheme = isDarkMode) {
        NavHost(
            navController = navController,
            startDestination = ROUTE_HOME
        ) {
            composable(ROUTE_HOME) {
                QuickAssistHomeScreen(
                    tickets = tickets,
                    searchQuery = homeSearchQuery,
                    isDarkMode = isDarkMode,
                    onSearchQueryChange = viewModel::updateHomeSearchQuery,
                    onSubmitQuery = { query ->
                        val createdId = viewModel.submitHomeQuery(query)
                        if (createdId != null) {
                            navController.navigate(ROUTE_CHAT)
                        }
                    },
                    onQuickFixClick = { category ->
                        viewModel.startQuickFix(category)
                        navController.navigate(ROUTE_CHAT)
                    },
                    onTicketClick = { ticketId ->
                        viewModel.selectTicket(ticketId)
                        navController.navigate(ROUTE_CHAT)
                    },
                    onVoiceClick = {
                        viewModel.openTroubleshooter(startListening = true)
                    },
                    onCameraClick = {
                        viewModel.openTroubleshooter(startListening = false)
                    },
                    onToggleDarkMode = viewModel::toggleDarkMode
                )
            }

            composable(ROUTE_CHAT) {
                ChatScreen(
                    ticket = activeTicket,
                    inputText = chatDraft,
                    aiBannerState = chatAiState,
                    onInputTextChange = viewModel::updateChatDraft,
                    onSendQuery = { text ->
                        viewModel.sendFollowUpMessage(text)
                    },
                    onBackClick = {
                        navController.popBackStack()
                    },
                    onHumanAgentClick = {
                        navController.navigate(ROUTE_HANDOFF)
                    },
                    onApplyInstantFix = { messageId ->
                        viewModel.applyInstantFix(activeTicket.id, messageId)
                    },
                    onSolvedClick = {
                        viewModel.markActiveTicketSolved()
                    },
                    onTryAnotherFixClick = {
                        viewModel.requestAlternativeFix()
                    },
                    onOpenTroubleshooterVoice = {
                        viewModel.openTroubleshooter(startListening = true)
                    },
                    onOpenTroubleshooterPhoto = {
                        viewModel.openTroubleshooter(startListening = false)
                    },
                    onRetryQuery = viewModel::retryLastMessage,
                    onDismissError = viewModel::dismissChatError
                )
            }

            composable(ROUTE_HANDOFF) {
                LaunchedEffect(activeTicket.id) {
                    viewModel.prepareHandoffSummary(activeTicket.id)
                }

                SmartHumanHandoffScreen(
                    ticket = activeTicket,
                    handoffAiState = handoffAiState,
                    onBackClick = {
                        navController.popBackStack()
                    },
                    onSendSummaryAndConnect = {
                        viewModel.sendSummaryAndConnect(activeTicket.id)
                    },
                    onReturnToChat = {
                        navController.popBackStack()
                    }
                )
            }
        }

        if (troubleshooterState.isVisible) {
            TroubleshooterModalSheet(
                state = troubleshooterState,
                onDismiss = viewModel::closeTroubleshooter,
                onToggleListening = viewModel::setVoiceListening,
                onTranscriptChange = viewModel::updateTroubleshooterTranscript,
                onScreenshotPicked = viewModel::onScreenshotPicked,
                onRemoveTag = viewModel::removeDetectedTag,
                onDiagnoseNow = {
                    viewModel.diagnoseFromTroubleshooter()
                    if (navController.currentDestination?.route != ROUTE_CHAT) {
                        navController.navigate(ROUTE_CHAT)
                    }
                }
            )
        }
    }
}
