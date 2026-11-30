package com.example.model

import android.net.Uri

object DesignAssets {
    const val USER_AVATAR_URL =
        "https://lh3.googleusercontent.com/aida/ALJJyrBUOw4cp9D4Fpafclr0V67H5ROMRcLS4iAaiF6_whKQ-KTCpeAp6knPU0X0MQ1TVIporJsMdddARGoPqHjhjvkutkDIi4zN5MLtketiBL51D7fxoa86c5N3hI3623LAsCpLkJCM72YUGP72PMKUCY9Rnw4dCp7rznpaApZGgwsqhS8q_ptC8XI1Uo4OgMsZV_VgGVfCsb_fivE1baMkCdVhbRkGU6IHjGYfineqJN6OK9cWkGg"

    const val ERROR_404_SCREENSHOT_URL =
        "https://lh3.googleusercontent.com/aida/ALJJyrBAoyES4kx5bE2z877wzAZDvx8EHfMDNb75PJ1sxAUe4wvnf0DH7DCUimpIzqvTIpX5vihT5qGtz8dgvKpp_zhAgCnWmZf5163EyRPNm8zpu1FSTXzUTByYzrN4nB4Y-AGcJVxsU0U4nLqiFJvHtUfr6wentsRo0vsFxdtRTvPfkgNe9EgwQHDJKSNJoRKI2KQ5SIlUWFjv0se-ln8kFG0_G37iUbm42bBbm5_8QS510mnMOB7KNgdTKcJ_sWfXNA"

    const val SPECIALIST_AVATAR_URL =
        "https://lh3.googleusercontent.com/aida/ALJJyrBdnBSce63vsyOz7eylHHiG9CTTpvlSdXW7GOSt-Bdcf7aLgtQ1jktCmv8CW-0q55MYga76OAP2nvHleFB1QIp0ofcWPlzCf_TBhpkJrO09v9FhLQQngzjvVlzC5lgV2-wxBkdzSTlHUpM-z5Fpj7XCUs7oNW-hKIRuYnzm_fv5GPJoxZ0UboB8gTvN-FUgm10t96dAVKgX_H17irPS7H4A1A-7oDcjdxSb8dHWljDKeFPFRhl_8jAPdGuatw"
}

enum class TicketStatus {
    IN_PROGRESS,
    RESOLVED,
    ESCALATED
}

enum class QuickFixCategory(
    val title: String,
    val estimatedFix: String,
    val defaultPrompt: String
) {
    TRACK_ORDER(
        title = "Track Order",
        estimatedFix = "~8s fix",
        defaultPrompt = "Where is my latest express order? Please check live carrier status and fix any delivery hold."
    ),
    INSTANT_REFUND(
        title = "Instant Refund",
        estimatedFix = "~12s fix",
        defaultPrompt = "I need an instant refund on my recent order—please verify eligibility and prepare the reversal."
    ),
    ACCOUNT_ACCESS(
        title = "Account Access",
        estimatedFix = "~10s fix",
        defaultPrompt = "I'm locked out of my account and need a fast 2FA or passkey recovery link."
    ),
    BILLING_ERROR(
        title = "Billing Error",
        estimatedFix = "~15s fix",
        defaultPrompt = "I spotted an unexpected billing error on my recent checkout statement—please inspect and fix it."
    )
}

enum class CardAccentStyle {
    SUCCESS,
    PRIMARY,
    WARNING
}

data class ResolutionCardData(
    val title: String,
    val badgeValue: String,
    val diagnosis: String,
    val step1Label: String = "1. Verified",
    val step2Label: String = "2. Matched",
    val step3Label: String = "3. Fix Ready",
    val actionLabel: String = "Apply Instant Fix",
    val technicalDetails: List<Pair<String, String>> = emptyList(),
    val accent: CardAccentStyle = CardAccentStyle.SUCCESS,
    val isApplied: Boolean = false
)

enum class MessageSender {
    USER,
    AI,
    SPECIALIST
}

data class ChatMessage(
    val id: String,
    val sender: MessageSender,
    val text: String = "",
    val responseDurationLabel: String? = null,
    val resolutionCard: ResolutionCardData? = null,
    val attachedScreenshotUri: Uri? = null,
    val attachedTags: List<String> = emptyList(),
    val isStreaming: Boolean = false
)

data class SupportTicket(
    val id: String,
    val title: String,
    val subtitleMeta: String,
    val status: TicketStatus,
    val category: QuickFixCategory,
    val timestampLabel: String,
    val messages: List<ChatMessage>,
    val handoffBullets: List<String>,
    val specialistName: String = "Marcus • Billing Specialist",
    val specialistWaitLabel: String = "Specialist available • ~1 min wait",
    val isHandoffConnected: Boolean = false
)

enum class TagTone {
    ERROR,
    INFO
}

data class DetectedIssueTag(
    val id: String,
    val label: String,
    val tone: TagTone
)

data class TroubleshooterUiState(
    val isVisible: Boolean = false,
    val isListening: Boolean = false,
    val elapsedSeconds: Int = 4,
    val transcript: String = "“My checkout page keeps showing a 404 error when I tap pay, and now I see two pending charges.”",
    val pickedImageUri: Uri? = null,
    val defaultScreenshotUrl: String = DesignAssets.ERROR_404_SCREENSHOT_URL,
    val matchConfidenceLabel: String = "98% match",
    val isScanningScreenshot: Boolean = false,
    val scanError: String? = null,
    val detectedTags: List<DetectedIssueTag> = listOf(
        DetectedIssueTag("tag_404", "Error 404 detected", TagTone.ERROR),
        DetectedIssueTag("tag_api", "Checkout API", TagTone.INFO)
    )
)

sealed interface AiBannerState {
    data object Idle : AiBannerState
    data class Loading(val label: String) : AiBannerState
    data class Error(val message: String) : AiBannerState
}
