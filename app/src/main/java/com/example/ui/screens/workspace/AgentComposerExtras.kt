package com.example.ui.screens.workspace

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.runtime.VoiceInputState
import com.example.ui.icons.AppIcons
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val VISION_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif")

fun isVisionImagePath(relPath: String): Boolean =
    relPath.substringAfterLast('.', "").lowercase() in VISION_IMAGE_EXTS

val VISION_QUICK_PROMPTS: List<String> = listOf(
    "Build UI from this screenshot",
    "Fix visual bug shown here",
    "Explain this layout & improve spacing"
)

@Composable
fun VoiceListeningBar(
    voiceState: VoiceInputState,
    activeLocaleTag: String,
    onCycleLocale: () -> Unit,
    onStop: () -> Unit,
    onDismissError: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val shape = RoundedCornerShape(FlightDeckRadii.Control)

    when (voiceState) {
        is VoiceInputState.Idle -> Unit
        is VoiceInputState.Error -> {
            Surface(
                color = colors.errorTint,
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.55f)),
                shape = shape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("voice_error_banner")
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Mic,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = voiceState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismissError,
                        modifier = Modifier.testTag("voice_error_dismiss_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Dismiss voice error",
                            tint = colors.error,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
        is VoiceInputState.Listening,
        is VoiceInputState.Partial -> {
            val rms = when (voiceState) {
                is VoiceInputState.Listening -> voiceState.rmsDb
                is VoiceInputState.Partial -> voiceState.rmsDb
                else -> 0f
            }
            val normalized = ((rms + 2f) / 12f).coerceIn(0.15f, 1f)
            val transcript = (voiceState as? VoiceInputState.Partial)?.transcript.orEmpty()

            Surface(
                color = colors.amberTint,
                border = BorderStroke(1.dp, colors.amber),
                shape = shape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("voice_listening_bar")
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Animated 5-bar waveform meter driven by SpeechRecognizer RMS dB
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.height(24.dp)
                    ) {
                        val multipliers = listOf(0.55f, 0.9f, 1.0f, 0.8f, 0.5f)
                        multipliers.forEachIndexed { idx, factor ->
                            val targetFraction = (normalized * factor).coerceIn(0.2f, 1f)
                            val heightFraction by animateFloatAsState(
                                targetValue = targetFraction,
                                animationSpec = tween(durationMillis = 110),
                                label = "voice_bar_$idx"
                            )
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height((22f * heightFraction).dp)
                                    .clip(CircleShape)
                                    .background(colors.amber)
                            )
                        }
                    }

                    Text(
                        text = transcript.ifBlank { "Listening..." },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onAmberTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Surface(
                        onClick = onCycleLocale,
                        shape = RoundedCornerShape(999.dp),
                        color = colors.panel,
                        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 32.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("voice_locale_chip")
                    ) {
                        Text(
                            text = if (activeLocaleTag.startsWith("hi", ignoreCase = true)) "HI" else "EN",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }

                    Surface(
                        onClick = onStop,
                        shape = CircleShape,
                        color = colors.error,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(34.dp)
                            .testTag("voice_stop_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AppIcons.Stop,
                                contentDescription = "Stop listening",
                                tint = colors.onError,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun VisionAttachmentStrip(
    imagePaths: List<String>,
    projectRootPath: String?,
    onRemoveImage: (String) -> Unit,
    onSelectQuickPrompt: (String) -> Unit
) {
    if (imagePaths.isEmpty()) return
    val colors = FlightDeckTheme.colors
    val shape = RoundedCornerShape(FlightDeckRadii.Control)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.panel)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            imagePaths.forEach { relPath ->
                val thumb by produceState<Bitmap?>(initialValue = null, relPath, projectRootPath) {
                    value = withContext(Dispatchers.IO) {
                        loadAttachmentThumbnailBitmap(projectRootPath, relPath, maxPx = 160)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(shape)
                        .background(colors.panelAlt)
                        .testTag("vision_thumb_${relPath.substringAfterLast('/')}")
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Attached image ${relPath.substringAfterLast('/')}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    } else {
                        Box(
                            modifier = Modifier.matchParentSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AppIcons.PhotoLibrary,
                                contentDescription = relPath.substringAfterLast('/'),
                                tint = colors.textMuted,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Surface(
                        onClick = { onRemoveImage(relPath) },
                        shape = CircleShape,
                        color = colors.canvas.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .minimumInteractiveComponentSize()
                            .size(22.dp)
                            .testTag("vision_remove_${relPath.substringAfterLast('/')}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Remove image",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            }
        }

        // Quick Vision-to-Code prompt chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VISION_QUICK_PROMPTS.forEachIndexed { idx, promptText ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = colors.amberTint,
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 36.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSelectQuickPrompt(promptText) }
                        .testTag("vision_quick_prompt_$idx")
                ) {
                    Text(
                        text = promptText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onAmberTint,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(1.dp))
    }
}

private fun loadAttachmentThumbnailBitmap(
    projectRootPath: String?,
    relativePath: String,
    maxPx: Int
): Bitmap? {
    if (projectRootPath.isNullOrBlank()) return null
    return runCatching {
        val root = File(projectRootPath).canonicalFile
        val rootPrefix = root.path.trimEnd(File.separatorChar) + File.separatorChar
        val target = File(root, relativePath).canonicalFile
        if (!target.path.startsWith(rootPrefix) || !target.exists() || !target.isFile) {
            return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(target.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(target.path, opts)
    }.getOrNull()
}
