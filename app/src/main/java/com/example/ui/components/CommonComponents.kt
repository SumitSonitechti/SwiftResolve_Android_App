package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.example.ui.theme.SwiftResolveThemeTokens

enum class StatusPillTone {
    SUCCESS,
    WARNING,
    PRIMARY
}

@Composable
fun StatusPillBadge(
    label: String,
    tone: StatusPillTone,
    modifier: Modifier = Modifier
) {
    val extended = SwiftResolveThemeTokens.extendedColors
    val (bgColor, dotColor, textColor) = when (tone) {
        StatusPillTone.SUCCESS -> Triple(
            extended.successContainer,
            extended.success,
            extended.onSuccessContainer
        )
        StatusPillTone.WARNING -> Triple(
            extended.warningContainer,
            extended.warning,
            extended.onWarningContainer
        )
        StatusPillTone.PRIMARY -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
    }

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = bgColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFeatureSettings = "tnum"
                ),
                color = textColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun NetworkAvatar(
    imageUrl: String,
    fallbackInitials: String,
    contentDescription: String,
    size: Dp,
    modifier: Modifier = Modifier,
    showOnlineDot: Boolean = false
) {
    val extended = SwiftResolveThemeTokens.extendedColors
    Box(modifier = modifier.size(size)) {
        SubcomposeAsyncImage(
            model = imageUrl,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            loading = {
                AvatarFallback(initials = fallbackInitials)
            },
            error = {
                AvatarFallback(initials = fallbackInitials)
            }
        )
        if (showOnlineDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(extended.success)
            )
        }
    }
}

@Composable
private fun AvatarFallback(initials: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initials,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}

@Composable
fun AnimatedVoiceWaveform(
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val barHeightsDp = listOf(16, 28, 40, 24, 36, 20, 40, 28, 16, 32, 20)
    val barDelaysMs = listOf(0, 120, 240, 360, 480, 160, 280, 400, 80, 200, 320)
    val transition = rememberInfiniteTransition(label = "voice_waveform")

    Row(
        modifier = modifier.height(40.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        barHeightsDp.forEachIndexed { index, heightDp ->
            val scaleY by transition.animateFloat(
                initialValue = 0.45f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 550,
                        delayMillis = barDelaysMs[index],
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "wave_bar_$index"
            )
            val appliedScale = if (isActive) scaleY else 0.72f
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(heightDp.dp)
                    .graphicsLayer {
                        this.scaleY = appliedScale
                        alpha = if (isActive) (0.65f + 0.35f * appliedScale) else 0.8f
                    }
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

@Composable
fun ErrorBannerCard(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extended = SwiftResolveThemeTokens.extendedColors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = extended.errorContainer,
        border = BorderStroke(1.dp, extended.error.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = extended.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            Surface(
                onClick = onDismiss,
                shape = CircleShape,
                color = Color.Transparent
            ) {
                Text(
                    text = "Dismiss",
                    style = MaterialTheme.typography.labelMedium,
                    color = extended.error,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }
    }
}
