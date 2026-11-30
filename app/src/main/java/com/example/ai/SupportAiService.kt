package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.model.CardAccentStyle
import com.example.model.ChatMessage
import com.example.model.DetectedIssueTag
import com.example.model.MessageSender
import com.example.model.QuickFixCategory
import com.example.model.ResolutionCardData
import com.example.model.TagTone
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "SupportAiService"
private const val MODEL_NAME = "gemini-3.8-flash"
private const val AI_TIMEOUT_MS = 60_000L

data class DiagnosisResult(
    val ticketTitle: String,
    val resolutionCard: ResolutionCardData,
    val handoffBullets: List<String>
)

data class ScreenshotScanResult(
    val confidencePercent: Int,
    val tags: List<DetectedIssueTag>,
    val suggestedTranscript: String?
)

class SupportAiService {

    private val diagnosisSchema = Schema.obj(
        properties = mapOf(
            "ticketTitle" to Schema.string(
                description = "Short 2 to 4 word support ticket title, e.g. Duplicate charge or Order reroute"
            ),
            "cardTitle" to Schema.string(
                description = "Concise resolution card headline, 2 to 4 words, e.g. Duplicate Charge Found"
            ),
            "badgeValue" to Schema.string(
                description = "Compact status or amount badge, e.g. $42.50, ETA 2h, Unlocked, or Approved"
            ),
            "diagnosis" to Schema.string(
                description = "Clear 1-sentence root-cause diagnosis and pre-approved instant resolution (max 110 characters)"
            ),
            "step1Label" to Schema.string(description = "Short step 1 label like 1. Verified"),
            "step2Label" to Schema.string(description = "Short step 2 label like 2. Matched"),
            "step3Label" to Schema.string(description = "Short step 3 label like 3. Fix Ready"),
            "actionLabel" to Schema.string(description = "Concise primary button text like Apply Instant Fix"),
            "accent" to Schema.enumeration(
                values = listOf("SUCCESS", "PRIMARY", "WARNING"),
                description = "Card visual accent"
            ),
            "detailLog" to Schema.string(description = "Short technical diagnostic reference code or log summary"),
            "detailPolicy" to Schema.string(description = "Short automated eligibility or SLA rule matched"),
            "detailOutcome" to Schema.string(description = "Exact effect when the user taps Apply Instant Fix"),
            "handoffBullets" to Schema.array(
                items = Schema.string(),
                description = "Exactly 3 concise single-sentence context bullets for human specialist escalation"
            )
        )
    )

    private val screenshotSchema = Schema.obj(
        properties = mapOf(
            "confidencePercent" to Schema.integer(description = "Match confidence integer between 75 and 99"),
            "tags" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "label" to Schema.string(description = "Short 2-3 word detected error or component tag"),
                        "tone" to Schema.enumeration(
                            values = listOf("ERROR", "INFO"),
                            description = "ERROR for faults/codes, INFO for affected component"
                        )
                    )
                ),
                description = "2 to 3 auto-detected issue tags from the screenshot"
            ),
            "observedSummary" to Schema.string(
                description = "Concise 1-sentence description of what the screenshot shows"
            )
        )
    )

    private val handoffSummarySchema = Schema.obj(
        properties = mapOf(
            "bullets" to Schema.array(
                items = Schema.string(),
                description = "Exactly 3 concise, factual escalation bullet points summarizing the user's ticket"
            )
        )
    )

    private val diagnosisModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = diagnosisSchema
                temperature = 0.3f
            },
            systemInstruction = content {
                text(
                    "You are SwiftResolve AI, an ultra-fast automated customer support engine. " +
                        "Always respond with concise, concrete, reassuring diagnostics and pre-approved instant fixes. " +
                        "Keep strings tight so they fit cleanly on mobile cards."
                )
            }
        )
    }

    private val screenshotModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = screenshotSchema
                temperature = 0.2f
            }
        )
    }

    private val handoffModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = handoffSummarySchema
                temperature = 0.2f
            }
        )
    }

    private val chatModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            systemInstruction = content {
                text(
                    "You are SwiftResolve AI in Instant Mode. Keep replies crisp (2-3 short sentences max), " +
                        "actionable, and empathetic. Reference the ticket ID when helpful and avoid verbose formatting."
                )
            }
        )
    }

    suspend fun diagnoseIssue(
        ticketId: String,
        issueText: String,
        category: QuickFixCategory,
        detectedTags: List<String> = emptyList(),
        screenshotBitmap: Bitmap? = null
    ): DiagnosisResult {
        return try {
            withTimeout(AI_TIMEOUT_MS) {
                val promptBuilder = buildString {
                    appendLine("Ticket ID: $ticketId")
                    appendLine("Category: ${category.title}")
                    appendLine("Customer issue: $issueText")
                    if (detectedTags.isNotEmpty()) {
                        appendLine("Auto-detected screenshot tags: ${detectedTags.joinToString(", ")}")
                    }
                    appendLine("Diagnose the issue and generate a structured instant resolution card.")
                }

                val response = if (screenshotBitmap != null) {
                    diagnosisModel.generateContent(
                        content {
                            image(screenshotBitmap)
                            text(promptBuilder)
                        }
                    )
                } else {
                    diagnosisModel.generateContent(promptBuilder)
                }

                val jsonText = response.text
                    ?: throw IllegalStateException("SwiftResolve AI returned an empty response.")
                val json = JSONObject(jsonText)

                val accent = when (json.optString("accent", "SUCCESS").uppercase()) {
                    "PRIMARY" -> CardAccentStyle.PRIMARY
                    "WARNING" -> CardAccentStyle.WARNING
                    else -> CardAccentStyle.SUCCESS
                }

                val bulletsArray = json.optJSONArray("handoffBullets")
                val bullets = mutableListOf<String>()
                if (bulletsArray != null) {
                    for (i in 0 until bulletsArray.length()) {
                        val item = bulletsArray.optString(i).trim()
                        if (item.isNotEmpty()) bullets.add(item)
                    }
                }
                if (bullets.isEmpty()) {
                    bullets.add("Reported ${category.title.lowercase()} issue on ticket $ticketId.")
                    bullets.add(json.optString("diagnosis", "Automated diagnostics completed."))
                    bullets.add("Instant resolution prepared and ready for confirmation.")
                }

                val details = listOf(
                    "Diagnostic Ref" to json.optString("detailLog", "SR-LOG-${ticketId.takeLast(4)}"),
                    "Matched Rule" to json.optString("detailPolicy", "Instant Auto-Approve SLA"),
                    "Action Effect" to json.optString("detailOutcome", "Executes immediately with receipt")
                )

                DiagnosisResult(
                    ticketTitle = json.optString("ticketTitle", category.title),
                    resolutionCard = ResolutionCardData(
                        title = json.optString("cardTitle", "${category.title} Ready"),
                        badgeValue = json.optString("badgeValue", "Ready"),
                        diagnosis = json.optString(
                            "diagnosis",
                            "Issue verified on $ticketId; instant automated resolution is pre-approved."
                        ),
                        step1Label = json.optString("step1Label", "1. Verified"),
                        step2Label = json.optString("step2Label", "2. Matched"),
                        step3Label = json.optString("step3Label", "3. Fix Ready"),
                        actionLabel = json.optString("actionLabel", "Apply Instant Fix"),
                        technicalDetails = details,
                        accent = accent,
                        isApplied = false
                    ),
                    handoffBullets = bullets.take(3)
                )
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Diagnosis timed out", e)
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Diagnosis failed", e)
            throw e
        }
    }

    suspend fun analyzeScreenshot(bitmap: Bitmap): ScreenshotScanResult {
        return try {
            withTimeout(AI_TIMEOUT_MS) {
                val response = screenshotModel.generateContent(
                    content {
                        image(bitmap)
                        text(
                            "Inspect this app or error screenshot for customer support troubleshooting. " +
                                "Extract 2-3 concise error/component tags and a brief one-sentence summary."
                        )
                    }
                )
                val jsonText = response.text
                    ?: throw IllegalStateException("Screenshot analysis returned empty response.")
                val json = JSONObject(jsonText)

                val confidence = json.optInt("confidencePercent", 94).coerceIn(70, 99)
                val tagsJson = json.optJSONArray("tags")
                val parsedTags = mutableListOf<DetectedIssueTag>()
                if (tagsJson != null) {
                    for (i in 0 until tagsJson.length()) {
                        val obj = tagsJson.optJSONObject(i) ?: continue
                        val label = obj.optString("label").trim()
                        if (label.isNotEmpty()) {
                            val tone = if (obj.optString("tone").equals("ERROR", ignoreCase = true)) {
                                TagTone.ERROR
                            } else {
                                TagTone.INFO
                            }
                            parsedTags.add(
                                DetectedIssueTag(
                                    id = "scan_${System.currentTimeMillis()}_$i",
                                    label = label,
                                    tone = tone
                                )
                            )
                        }
                    }
                }
                val summary = json.optString("observedSummary").trim().takeIf { it.isNotEmpty() }
                ScreenshotScanResult(
                    confidencePercent = confidence,
                    tags = parsedTags.take(3),
                    suggestedTranscript = summary
                )
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Screenshot analysis timed out", e)
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Screenshot analysis failed", e)
            throw e
        }
    }

    suspend fun generateHandoffSummary(
        ticketId: String,
        messages: List<ChatMessage>
    ): List<String> {
        return try {
            withTimeout(AI_TIMEOUT_MS) {
                val transcript = messages.joinToString("\n") { msg ->
                    val role = when (msg.sender) {
                        MessageSender.USER -> "Customer"
                        MessageSender.AI -> "SwiftResolve AI"
                        MessageSender.SPECIALIST -> "Specialist"
                    }
                    val cardSummary = msg.resolutionCard?.let {
                        " [Resolution Card: ${it.title} (${it.badgeValue}) - ${it.diagnosis}]"
                    }.orEmpty()
                    "$role: ${msg.text}$cardSummary"
                }

                val response = handoffModel.generateContent(
                    "Create exactly 3 concise, zero-repeat escalation bullet points for a human specialist taking over ticket $ticketId.\n\nConversation:\n$transcript"
                )
                val jsonText = response.text
                    ?: throw IllegalStateException("Handoff summary returned empty response.")
                val json = JSONObject(jsonText)
                val arr = json.optJSONArray("bullets")
                val bullets = mutableListOf<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val b = arr.optString(i).trim()
                        if (b.isNotEmpty()) bullets.add(b)
                    }
                }
                if (bullets.isEmpty()) {
                    throw IllegalStateException("No summary points returned.")
                }
                bullets.take(3)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Handoff summary timed out", e)
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Handoff summary failed", e)
            throw e
        }
    }

    fun streamFollowUp(
        ticketId: String,
        ticketTitle: String,
        history: List<ChatMessage>,
        userFollowUp: String
    ): Flow<String> {
        val contextHistory = history.takeLast(6).joinToString("\n") { msg ->
            val who = if (msg.sender == MessageSender.USER) "User" else "AI"
            val body = msg.text.ifBlank { msg.resolutionCard?.diagnosis.orEmpty() }
            "$who: $body"
        }
        val prompt = buildString {
            appendLine("Ticket: $ticketId ($ticketTitle)")
            appendLine("Recent conversation:")
            appendLine(contextHistory)
            appendLine("New user message: $userFollowUp")
            appendLine("Reply concisely as SwiftResolve AI in 2-3 helpful sentences.")
        }
        return chatModel.generateContentStream(prompt).mapNotNull { chunk -> chunk.text }
    }
}
