package com.example.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.SupportAiService
import com.example.model.AiBannerState
import com.example.model.CardAccentStyle
import com.example.model.ChatMessage
import com.example.model.DesignAssets
import com.example.model.DetectedIssueTag
import com.example.model.MessageSender
import com.example.model.QuickFixCategory
import com.example.model.ResolutionCardData
import com.example.model.SupportTicket
import com.example.model.TagTone
import com.example.model.TicketStatus
import com.example.model.TroubleshooterUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.Locale
import kotlin.math.max

private const val TAG = "SupportViewModel"

class SupportViewModel(
    private val aiService: SupportAiService = SupportAiService()
) : ViewModel() {

    private var nextTicketNumber = 8501
    private var voiceTimerJob: Job? = null
    private var lastPickedBitmap: Bitmap? = null
    private val ticketsWithModifiedConversations = mutableSetOf<String>()

    private val _tickets = MutableStateFlow(seedInitialTickets())
    val tickets: StateFlow<List<SupportTicket>> = _tickets.asStateFlow()

    private val _activeTicketId = MutableStateFlow("#SR-8492")
    val activeTicketId: StateFlow<String> = _activeTicketId.asStateFlow()

    private val _chatAiState = MutableStateFlow<AiBannerState>(AiBannerState.Idle)
    val chatAiState: StateFlow<AiBannerState> = _chatAiState.asStateFlow()

    private val _handoffAiState = MutableStateFlow<AiBannerState>(AiBannerState.Idle)
    val handoffAiState: StateFlow<AiBannerState> = _handoffAiState.asStateFlow()

    private val _troubleshooterState = MutableStateFlow(TroubleshooterUiState())
    val troubleshooterState: StateFlow<TroubleshooterUiState> = _troubleshooterState.asStateFlow()

    private val _isDarkMode = MutableStateFlow(false)
    val isDarkMode: StateFlow<Boolean> = _isDarkMode.asStateFlow()

    private val _homeSearchQuery = MutableStateFlow("")
    val homeSearchQuery: StateFlow<String> = _homeSearchQuery.asStateFlow()

    private val _chatDraft = MutableStateFlow("")
    val chatDraft: StateFlow<String> = _chatDraft.asStateFlow()

    fun toggleDarkMode() {
        _isDarkMode.update { !it }
    }

    fun updateHomeSearchQuery(value: String) {
        _homeSearchQuery.value = value
    }

    fun updateChatDraft(value: String) {
        _chatDraft.value = value
    }

    fun selectTicket(ticketId: String) {
        _activeTicketId.value = ticketId
        _chatAiState.value = AiBannerState.Idle
    }

    fun getTicketById(ticketId: String): SupportTicket? {
        return _tickets.value.firstOrNull { it.id == ticketId }
    }

    fun startQuickFix(category: QuickFixCategory): String {
        val ticketId = allocateTicketId()
        val userMsg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_u",
            sender = MessageSender.USER,
            text = category.defaultPrompt
        )
        val newTicket = SupportTicket(
            id = ticketId,
            title = category.title,
            subtitleMeta = "$ticketId • Just now",
            status = TicketStatus.IN_PROGRESS,
            category = category,
            timestampLabel = "Today • Just now",
            messages = listOf(userMsg),
            handoffBullets = listOf(
                "Initiated 1-tap ${category.title} request on $ticketId.",
                "Running automated diagnostics via SwiftResolve AI.",
                "Ready for instant fix or specialist review."
            ),
            specialistName = specialistForCategory(category)
        )
        prependTicket(newTicket)
        _activeTicketId.value = ticketId
        ticketsWithModifiedConversations.add(ticketId)
        runLiveDiagnosis(
            ticketId = ticketId,
            issueText = category.defaultPrompt,
            category = category
        )
        return ticketId
    }

    fun submitHomeQuery(rawQuery: String): String? {
        val query = rawQuery.trim()
        if (query.isEmpty()) return null
        _homeSearchQuery.value = ""

        val category = inferCategory(query)
        val ticketId = allocateTicketId()
        val userMsg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_u",
            sender = MessageSender.USER,
            text = query
        )
        val newTicket = SupportTicket(
            id = ticketId,
            title = query.take(28).let { if (query.length > 28) "$it…" else it },
            subtitleMeta = "$ticketId • Just now",
            status = TicketStatus.IN_PROGRESS,
            category = category,
            timestampLabel = "Today • Just now",
            messages = listOf(userMsg),
            handoffBullets = listOf(
                "Customer reported: $query",
                "Categorized under ${category.title} for ticket $ticketId.",
                "Awaiting automated resolution confirmation."
            ),
            specialistName = specialistForCategory(category)
        )
        prependTicket(newTicket)
        _activeTicketId.value = ticketId
        ticketsWithModifiedConversations.add(ticketId)
        runLiveDiagnosis(
            ticketId = ticketId,
            issueText = query,
            category = category
        )
        return ticketId
    }

    private var lastUserFollowUp: String? = null

    fun sendFollowUpMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        val ticketId = _activeTicketId.value
        val ticket = getTicketById(ticketId) ?: return
        _chatDraft.value = ""
        lastUserFollowUp = text

        val userMsg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_u",
            sender = MessageSender.USER,
            text = text
        )
        val streamingId = "msg_${System.currentTimeMillis()}_ai"
        val placeholderAiMsg = ChatMessage(
            id = streamingId,
            sender = MessageSender.AI,
            text = "",
            responseDurationLabel = "SwiftResolve AI • Streaming…",
            isStreaming = true
        )

        updateTicket(ticketId) { current ->
            current.copy(messages = current.messages + userMsg + placeholderAiMsg)
        }
        ticketsWithModifiedConversations.add(ticketId)
        streamGeminiReply(
            ticketId = ticket.id,
            ticketTitle = ticket.title,
            history = ticket.messages,
            userMessage = text,
            streamingMessageId = streamingId
        )
    }

    fun retryLastMessage() {
        val query = lastUserFollowUp ?: return
        val ticketId = _activeTicketId.value
        val ticket = getTicketById(ticketId) ?: return
        val streamingId = "msg_${System.currentTimeMillis()}_ai"
        val placeholderAiMsg = ChatMessage(
            id = streamingId,
            sender = MessageSender.AI,
            text = "",
            responseDurationLabel = "SwiftResolve AI • Streaming…",
            isStreaming = true
        )
        updateTicket(ticketId) { current ->
            current.copy(messages = current.messages + placeholderAiMsg)
        }
        streamGeminiReply(
            ticketId = ticket.id,
            ticketTitle = ticket.title,
            history = ticket.messages.dropLast(1),
            userMessage = query,
            streamingMessageId = streamingId
        )
    }

    private fun streamGeminiReply(
        ticketId: String,
        ticketTitle: String,
        history: List<ChatMessage>,
        userMessage: String,
        streamingMessageId: String
    ) {
        viewModelScope.launch {
            _chatAiState.value = AiBannerState.Loading("SwiftResolve AI is replying…")
            val startMs = System.currentTimeMillis()
            val accumulated = StringBuilder()
            try {
                withTimeout(60_000L) {
                    aiService.streamFollowUp(
                        ticketId = ticketId,
                        ticketTitle = ticketTitle,
                        history = history,
                        userFollowUp = userMessage
                    ).collect { chunk ->
                        accumulated.append(chunk)
                        updateMessage(ticketId, streamingMessageId) { msg ->
                            msg.copy(text = accumulated.toString(), isStreaming = true)
                        }
                    }
                }
                val elapsedSec = max(0.3, (System.currentTimeMillis() - startMs) / 1000.0)
                val finalText = accumulated.toString().trim()
                if (finalText.isBlank()) {
                    removeMessage(ticketId, streamingMessageId)
                    _chatAiState.value = AiBannerState.Error("SwiftResolve AI returned an empty reply. Please try again.")
                } else {
                    updateMessage(ticketId, streamingMessageId) { msg ->
                        msg.copy(
                            text = finalText,
                            responseDurationLabel = String.format(Locale.US, "SwiftResolve AI • %.1fs", elapsedSec),
                            isStreaming = false
                        )
                    }
                    _chatAiState.value = AiBannerState.Idle
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Follow-up stream timed out", e)
                removeMessage(ticketId, streamingMessageId)
                _chatAiState.value = AiBannerState.Error("Request timed out after 60 seconds. Tap retry or send again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Follow-up stream failed", e)
                removeMessage(ticketId, streamingMessageId)
                _chatAiState.value = AiBannerState.Error(
                    e.localizedMessage ?: "Unable to reach SwiftResolve AI right now."
                )
            }
        }
    }

    fun requestAlternativeFix() {
        val ticketId = _activeTicketId.value
        val ticket = getTicketById(ticketId) ?: return
        val prompt = "Try another fix for ${ticket.title} (${ticket.id}). Provide an alternative pre-approved instant resolution."
        val userMsg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_u",
            sender = MessageSender.USER,
            text = "Try another fix"
        )
        updateTicket(ticketId) { it.copy(messages = it.messages + userMsg) }
        ticketsWithModifiedConversations.add(ticketId)
        runLiveDiagnosis(
            ticketId = ticketId,
            issueText = prompt,
            category = ticket.category
        )
    }

    fun applyInstantFix(ticketId: String, messageId: String) {
        updateTicket(ticketId) { ticket ->
            val updatedMessages = ticket.messages.map { msg ->
                if (msg.id == messageId && msg.resolutionCard != null) {
                    msg.copy(
                        resolutionCard = msg.resolutionCard.copy(
                            isApplied = true,
                            step3Label = "3. Applied",
                            actionLabel = "Fix Applied"
                        )
                    )
                } else {
                    msg
                }
            }
            val confirmationMsg = ChatMessage(
                id = "msg_${System.currentTimeMillis()}_confirm",
                sender = MessageSender.AI,
                text = "Instant fix executed for ${ticket.id}. A confirmation receipt has been sent to your email and your ticket is now marked Resolved.",
                responseDurationLabel = "SwiftResolve AI • 0.6s"
            )
            ticket.copy(
                status = TicketStatus.RESOLVED,
                subtitleMeta = "${ticket.id} • Fixed in 12s",
                messages = updatedMessages + confirmationMsg
            )
        }
        ticketsWithModifiedConversations.add(ticketId)
    }

    fun markActiveTicketSolved() {
        val ticketId = _activeTicketId.value
        val userMsg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_solved_u",
            sender = MessageSender.USER,
            text = "Solved my issue!"
        )
        val aiMsg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_solved_a",
            sender = MessageSender.AI,
            text = "Glad we could fix that quickly! Ticket $ticketId is closed—reach out anytime if anything else pops up.",
            responseDurationLabel = "SwiftResolve AI • 0.4s"
        )
        updateTicket(ticketId) { ticket ->
            ticket.copy(
                status = TicketStatus.RESOLVED,
                subtitleMeta = "${ticket.id} • Fixed in 11s",
                messages = ticket.messages + userMsg + aiMsg
            )
        }
    }

    fun dismissChatError() {
        _chatAiState.value = AiBannerState.Idle
    }

    // --- Voice & Screenshot Troubleshooter ---

    fun openTroubleshooter(startListening: Boolean = false) {
        _troubleshooterState.update { state ->
            state.copy(
                isVisible = true,
                scanError = null
            )
        }
        if (startListening) {
            setVoiceListening(true)
        }
    }

    fun closeTroubleshooter() {
        setVoiceListening(false)
        _troubleshooterState.update { it.copy(isVisible = false) }
    }

    fun setVoiceListening(listening: Boolean) {
        voiceTimerJob?.cancel()
        _troubleshooterState.update { state ->
            state.copy(
                isListening = listening,
                elapsedSeconds = if (listening) 0 else state.elapsedSeconds
            )
        }
        if (listening) {
            voiceTimerJob = viewModelScope.launch {
                while (isActive) {
                    delay(1000L)
                    _troubleshooterState.update { it.copy(elapsedSeconds = it.elapsedSeconds + 1) }
                }
            }
        }
    }

    fun updateTroubleshooterTranscript(text: String) {
        _troubleshooterState.update { it.copy(transcript = text) }
    }

    fun removeDetectedTag(tagId: String) {
        _troubleshooterState.update { state ->
            state.copy(detectedTags = state.detectedTags.filterNot { it.id == tagId })
        }
    }

    fun onScreenshotPicked(uri: Uri, bitmap: Bitmap?) {
        lastPickedBitmap = bitmap
        _troubleshooterState.update { state ->
            state.copy(
                pickedImageUri = uri,
                isScanningScreenshot = bitmap != null,
                matchConfidenceLabel = if (bitmap != null) "Scanning…" else state.matchConfidenceLabel,
                scanError = null
            )
        }
        if (bitmap == null) return

        viewModelScope.launch {
            try {
                val result = aiService.analyzeScreenshot(bitmap)
                _troubleshooterState.update { state ->
                    state.copy(
                        isScanningScreenshot = false,
                        matchConfidenceLabel = "${result.confidencePercent}% match",
                        detectedTags = if (result.tags.isNotEmpty()) result.tags else state.detectedTags,
                        transcript = result.suggestedTranscript?.let { "“$it”" } ?: state.transcript,
                        scanError = null
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Screenshot scan timed out", e)
                _troubleshooterState.update { state ->
                    state.copy(
                        isScanningScreenshot = false,
                        matchConfidenceLabel = "Timeout",
                        scanError = "Screenshot scan timed out after 60s. You can still tap Diagnose & Fix Now."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Screenshot scan failed", e)
                _troubleshooterState.update { state ->
                    state.copy(
                        isScanningScreenshot = false,
                        matchConfidenceLabel = "Scan failed",
                        scanError = e.localizedMessage ?: "Unable to scan screenshot right now."
                    )
                }
            }
        }
    }

    fun diagnoseFromTroubleshooter(): String {
        val state = _troubleshooterState.value
        val cleanedTranscript = state.transcript.trim().trim('“', '”', '"')
            .ifBlank { "Please inspect my error screenshot and apply an instant fix." }
        val activeTags = state.detectedTags.map { it.label }
        val pickedUri = state.pickedImageUri
        val bitmapToAnalyze = lastPickedBitmap

        closeTroubleshooter()

        val ticketId = _activeTicketId.value
        val existingTicket = getTicketById(ticketId)

        val targetTicketId = if (existingTicket != null) {
            val userMsg = ChatMessage(
                id = "msg_${System.currentTimeMillis()}_ts",
                sender = MessageSender.USER,
                text = cleanedTranscript,
                attachedScreenshotUri = pickedUri,
                attachedTags = activeTags
            )
            updateTicket(ticketId) { ticket ->
                ticket.copy(
                    status = TicketStatus.IN_PROGRESS,
                    messages = ticket.messages + userMsg
                )
            }
            ticketId
        } else {
            val newId = allocateTicketId()
            val cat = inferCategory(cleanedTranscript)
            val userMsg = ChatMessage(
                id = "msg_${System.currentTimeMillis()}_ts",
                sender = MessageSender.USER,
                text = cleanedTranscript,
                attachedScreenshotUri = pickedUri,
                attachedTags = activeTags
            )
            prependTicket(
                SupportTicket(
                    id = newId,
                    title = activeTags.firstOrNull() ?: cat.title,
                    subtitleMeta = "$newId • Just now",
                    status = TicketStatus.IN_PROGRESS,
                    category = cat,
                    timestampLabel = "Today • Just now",
                    messages = listOf(userMsg),
                    handoffBullets = listOf(
                        cleanedTranscript,
                        "Attached screenshot with tags: ${activeTags.joinToString(", ").ifBlank { "None" }}.",
                        "Diagnosing root cause via SwiftResolve AI."
                    ),
                    specialistName = specialistForCategory(cat)
                )
            )
            _activeTicketId.value = newId
            newId
        }

        ticketsWithModifiedConversations.add(targetTicketId)
        val cat = getTicketById(targetTicketId)?.category ?: inferCategory(cleanedTranscript)
        runLiveDiagnosis(
            ticketId = targetTicketId,
            issueText = cleanedTranscript,
            category = cat,
            detectedTags = activeTags,
            screenshotBitmap = bitmapToAnalyze
        )
        return targetTicketId
    }

    // --- Smart Human Handoff ---

    fun prepareHandoffSummary(ticketId: String) {
        val ticket = getTicketById(ticketId) ?: return
        // Preserve the exact curated 3-bullet summary on unmodified #SR-8492; refresh dynamically for modified/new tickets
        if (!ticketsWithModifiedConversations.contains(ticketId) && ticket.handoffBullets.size >= 3) {
            _handoffAiState.value = AiBannerState.Idle
            return
        }

        viewModelScope.launch {
            _handoffAiState.value = AiBannerState.Loading("Generating zero-repeat AI context summary…")
            try {
                val bullets = aiService.generateHandoffSummary(ticket.id, ticket.messages)
                updateTicket(ticketId) { it.copy(handoffBullets = bullets) }
                ticketsWithModifiedConversations.remove(ticketId)
                _handoffAiState.value = AiBannerState.Idle
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Handoff summary timed out", e)
                _handoffAiState.value = AiBannerState.Error("Summary refresh timed out. Existing context is still ready to send.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Handoff summary failed", e)
                _handoffAiState.value = AiBannerState.Error(
                    e.localizedMessage ?: "Could not refresh AI summary; existing context is ready."
                )
            }
        }
    }

    fun sendSummaryAndConnect(ticketId: String) {
        updateTicket(ticketId) { ticket ->
            if (ticket.isHandoffConnected) return@updateTicket ticket
            val specialistShortName = ticket.specialistName.substringBefore(" •")
            val handoffMsg = ChatMessage(
                id = "msg_${System.currentTimeMillis()}_spec",
                sender = MessageSender.SPECIALIST,
                text = "Hi Maya, I'm $specialistShortName. I've reviewed your SwiftResolve AI summary for ${ticket.id}—no need to repeat anything. I'm finalizing your request right now.",
                responseDurationLabel = "${ticket.specialistName} • Live"
            )
            ticket.copy(
                status = TicketStatus.ESCALATED,
                isHandoffConnected = true,
                specialistWaitLabel = "Connected now • Context received",
                messages = ticket.messages + handoffMsg
            )
        }
    }

    // --- Internal Helpers ---

    private fun runLiveDiagnosis(
        ticketId: String,
        issueText: String,
        category: QuickFixCategory,
        detectedTags: List<String> = emptyList(),
        screenshotBitmap: Bitmap? = null
    ) {
        viewModelScope.launch {
            _chatAiState.value = AiBannerState.Loading("SwiftResolve AI is diagnosing $ticketId…")
            val startMs = System.currentTimeMillis()
            try {
                val result = aiService.diagnoseIssue(
                    ticketId = ticketId,
                    issueText = issueText,
                    category = category,
                    detectedTags = detectedTags,
                    screenshotBitmap = screenshotBitmap
                )
                val elapsedSec = max(0.4, (System.currentTimeMillis() - startMs) / 1000.0)
                val aiMsg = ChatMessage(
                    id = "msg_${System.currentTimeMillis()}_card",
                    sender = MessageSender.AI,
                    responseDurationLabel = String.format(Locale.US, "SwiftResolve AI • %.1fs", elapsedSec),
                    resolutionCard = result.resolutionCard
                )
                updateTicket(ticketId) { current ->
                    current.copy(
                        title = result.ticketTitle.ifBlank { current.title },
                        messages = current.messages + aiMsg,
                        handoffBullets = result.handoffBullets
                    )
                }
                ticketsWithModifiedConversations.remove(ticketId)
                _chatAiState.value = AiBannerState.Idle
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Live diagnosis timed out", e)
                _chatAiState.value = AiBannerState.Error("Diagnosis timed out after 60 seconds. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Live diagnosis failed", e)
                _chatAiState.value = AiBannerState.Error(
                    e.localizedMessage ?: "Unable to complete AI diagnosis. Please retry."
                )
            }
        }
    }

    private fun allocateTicketId(): String {
        val id = "#SR-$nextTicketNumber"
        nextTicketNumber += 1
        return id
    }

    private fun prependTicket(ticket: SupportTicket) {
        _tickets.update { listOf(ticket) + it }
    }

    private fun updateTicket(ticketId: String, transform: (SupportTicket) -> SupportTicket) {
        _tickets.update { list ->
            list.map { if (it.id == ticketId) transform(it) else it }
        }
    }

    private fun updateMessage(ticketId: String, messageId: String, transform: (ChatMessage) -> ChatMessage) {
        updateTicket(ticketId) { ticket ->
            ticket.copy(
                messages = ticket.messages.map { if (it.id == messageId) transform(it) else it }
            )
        }
    }

    private fun removeMessage(ticketId: String, messageId: String) {
        updateTicket(ticketId) { ticket ->
            ticket.copy(messages = ticket.messages.filterNot { it.id == messageId })
        }
    }

    private fun inferCategory(text: String): QuickFixCategory {
        val lower = text.lowercase(Locale.US)
        return when {
            lower.contains("refund") || lower.contains("return") || lower.contains("reversal") -> QuickFixCategory.INSTANT_REFUND
            lower.contains("order") || lower.contains("parcel") || lower.contains("ship") || lower.contains("track") || lower.contains("deliver") -> QuickFixCategory.TRACK_ORDER
            lower.contains("login") || lower.contains("password") || lower.contains("2fa") || lower.contains("passkey") || lower.contains("account") || lower.contains("locked") -> QuickFixCategory.ACCOUNT_ACCESS
            else -> QuickFixCategory.BILLING_ERROR
        }
    }

    private fun specialistForCategory(category: QuickFixCategory): String {
        return when (category) {
            QuickFixCategory.TRACK_ORDER -> "Marcus • Logistics Specialist"
            QuickFixCategory.INSTANT_REFUND -> "Marcus • Refunds Specialist"
            QuickFixCategory.ACCOUNT_ACCESS -> "Marcus • Security Specialist"
            QuickFixCategory.BILLING_ERROR -> "Marcus • Billing Specialist"
        }
    }

    private fun seedInitialTickets(): List<SupportTicket> {
        return listOf(
            SupportTicket(
                id = "#SR-8492",
                title = "Duplicate charge",
                subtitleMeta = "#SR-8492 • 2m ago",
                status = TicketStatus.IN_PROGRESS,
                category = QuickFixCategory.BILLING_ERROR,
                timestampLabel = "Today • 1:02 AM",
                messages = listOf(
                    ChatMessage(
                        id = "seed_8492_u1",
                        sender = MessageSender.USER,
                        text = "I was charged twice for order #SR-8492 at checkout."
                    ),
                    ChatMessage(
                        id = "seed_8492_a1",
                        sender = MessageSender.AI,
                        responseDurationLabel = "SwiftResolve AI • 1.2s",
                        resolutionCard = ResolutionCardData(
                            title = "Duplicate Charge Found",
                            badgeValue = "$42.50",
                            diagnosis = "Gateway timeout billed #SR-8492 twice; instant reversal is pre-approved.",
                            step1Label = "1. Verified",
                            step2Label = "2. Matched",
                            step3Label = "3. Fix Ready",
                            actionLabel = "Apply Instant Fix",
                            technicalDetails = listOf(
                                "Duplicate Txn" to "TXN-99418-B (Retry Timeout)",
                                "Refund Amount" to "$42.50 → Visa •••• 4821",
                                "Settlement ETA" to "Instant hold release (< 60s)"
                            ),
                            accent = CardAccentStyle.SUCCESS,
                            isApplied = false
                        )
                    )
                ),
                handoffBullets = listOf(
                    "Reported duplicate $42.50 charge on order #SR-8492.",
                    "Verified Error 404 checkout screenshot and gateway timeout logs.",
                    "Pre-authorized instant reversal; awaiting final agent sign-off."
                ),
                specialistName = "Marcus • Billing Specialist",
                specialistWaitLabel = "Specialist available • ~1 min wait"
            ),
            SupportTicket(
                id = "#SR-8410",
                title = "Express parcel rerouted",
                subtitleMeta = "#SR-8410 • Fixed in 11s",
                status = TicketStatus.RESOLVED,
                category = QuickFixCategory.TRACK_ORDER,
                timestampLabel = "Yesterday • 6:41 PM",
                messages = listOf(
                    ChatMessage(
                        id = "seed_8410_u1",
                        sender = MessageSender.USER,
                        text = "My express parcel #SR-8410 went to my old office address—can you reroute it?"
                    ),
                    ChatMessage(
                        id = "seed_8410_a1",
                        sender = MessageSender.AI,
                        responseDurationLabel = "SwiftResolve AI • 1.1s",
                        resolutionCard = ResolutionCardData(
                            title = "Carrier Reroute Confirmed",
                            badgeValue = "ETA 2h",
                            diagnosis = "Intercepted parcel #SR-8410 at regional hub and updated delivery address.",
                            step1Label = "1. Verified",
                            step2Label = "2. Matched",
                            step3Label = "3. Applied",
                            actionLabel = "Fix Applied",
                            technicalDetails = listOf(
                                "Carrier Hub" to "SF Metro Express Hub #04",
                                "New Destination" to "Saved Home Address (Verified)",
                                "Updated ETA" to "Delivered today at 4:15 PM"
                            ),
                            accent = CardAccentStyle.PRIMARY,
                            isApplied = true
                        )
                    )
                ),
                handoffBullets = listOf(
                    "Requested live courier reroute for express parcel #SR-8410.",
                    "Verified parcel had not departed regional distribution hub.",
                    "Reroute applied automatically in 11 seconds with zero fee."
                ),
                specialistName = "Marcus • Logistics Specialist"
            ),
            SupportTicket(
                id = "#SR-8304",
                title = "2FA backup code reset",
                subtitleMeta = "#SR-8304 • Fixed in 9s",
                status = TicketStatus.RESOLVED,
                category = QuickFixCategory.ACCOUNT_ACCESS,
                timestampLabel = "Nov 28 • 11:18 AM",
                messages = listOf(
                    ChatMessage(
                        id = "seed_8304_u1",
                        sender = MessageSender.USER,
                        text = "I switched phones and need fresh 2FA backup codes for my account."
                    ),
                    ChatMessage(
                        id = "seed_8304_a1",
                        sender = MessageSender.AI,
                        responseDurationLabel = "SwiftResolve AI • 0.9s",
                        resolutionCard = ResolutionCardData(
                            title = "Passkey & 2FA Restored",
                            badgeValue = "Verified",
                            diagnosis = "Device identity verified; new single-use backup codes provisioned securely.",
                            step1Label = "1. Verified",
                            step2Label = "2. Matched",
                            step3Label = "3. Applied",
                            actionLabel = "Fix Applied",
                            technicalDetails = listOf(
                                "Identity Check" to "Hardware Passkey Attestation",
                                "Codes Issued" to "8 Single-Use Recovery Codes",
                                "Old Token" to "Revoked immediately"
                            ),
                            accent = CardAccentStyle.SUCCESS,
                            isApplied = true
                        )
                    )
                ),
                handoffBullets = listOf(
                    "Requested 2FA backup code rotation on ticket #SR-8304.",
                    "Verified trusted device passkey attestation.",
                    "Provisioned fresh backup codes and revoked legacy authenticator."
                ),
                specialistName = "Marcus • Security Specialist"
            )
        )
    }

    override fun onCleared() {
        voiceTimerJob?.cancel()
        super.onCleared()
    }
}
