package id.my.amzadin14.obs.ui

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.my.amzadin14.obs.data.ObsAudioMath
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsAudioInput
import uniffi.obs_core.ObsAudioMeter
import uniffi.obs_core.ObsMeterChannel
import uniffi.obs_core.ObsStateSnapshot

@Composable
fun AudioMixerPane(
    state: ObsStateSnapshot,
    audioMetersFlow: StateFlow<Map<String, ObsAudioMeter>>,
    onOpenConnect: () -> Unit,
    onSetInputMuted: (inputName: String, muted: Boolean) -> Unit,
    onSetInputVolume: (inputName: String, faderPos: Float) -> Unit,
    onFinishInputVolumeDrag: (inputName: String) -> Unit,
    modifier: Modifier = Modifier,
    hasSavedHosts: Boolean = false,
    onScanQr: () -> Unit = onOpenConnect,
    onAddHost: () -> Unit = onOpenConnect,
    onUpdateActiveHost: () -> Unit = onOpenConnect,
    onDisconnect: () -> Unit = {},
    initialShowAll: Boolean = false,
    initialMixerLocked: Boolean = false,
) {
    if (state.status != ConnectionStatus.CONNECTED) {
        ConnectionEmptyState(
            state = state,
            onOpenHosts = onOpenConnect,
            hasSavedHosts = hasSavedHosts,
            onScanQr = onScanQr,
            onAddHost = onAddHost,
            onUpdateActiveHost = onUpdateActiveHost,
            onDisconnect = onDisconnect,
        )
        return
    }

    var showAll by rememberSaveable { mutableStateOf(initialShowAll) }
    var mixerLocked by rememberSaveable { mutableStateOf(initialMixerLocked) }

    val visibleInputs = if (showAll) {
        state.audioInputs
    } else {
        state.audioInputs.filter { it.isGlobal || it.inProgramScene }
    }

    Column(modifier = modifier.fillMaxSize()) {
        MixerToolbar(
            showAll = showAll,
            onToggleShowAll = { showAll = !showAll },
            mixerLocked = mixerLocked,
            onToggleMixerLock = { mixerLocked = it },
        )

        if (visibleInputs.isEmpty()) {
            val subtitle = if (state.audioInputs.isEmpty()) {
                "No Audio Inputs found in this Scene Collection."
            } else {
                "No Audio Inputs in the current Program Scene. Tap \"Show All\" to view all inputs."
            }
            PlaceholderPane(
                title = "No Active Audio Inputs",
                subtitle = subtitle,
            )
            return
        }

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(visibleInputs, key = { it.name }) { input ->
                AudioInputCard(
                    input = input,
                    mixerLocked = mixerLocked,
                    audioMetersFlow = audioMetersFlow,
                    onToggleMute = { onSetInputMuted(input.name, !input.muted) },
                    onVolumeChange = { pos -> onSetInputVolume(input.name, pos) },
                    onVolumeChangeFinished = { onFinishInputVolumeDrag(input.name) },
                )
            }
        }
    }
}

@Composable
private fun MixerToolbar(
    showAll: Boolean,
    onToggleShowAll: () -> Unit,
    mixerLocked: Boolean,
    onToggleMixerLock: (Boolean) -> Unit,
) {
    val broadcast = LocalBroadcastColors.current
    Surface(
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FilterChip(
                selected = showAll,
                onClick = onToggleShowAll,
                label = { Text("Show All") },
                leadingIcon = if (showAll) {
                    {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (mixerLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    contentDescription = null,
                    tint = if (mixerLocked) broadcast.warningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Mixer Lock",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (mixerLocked) FontWeight.Bold else FontWeight.Medium,
                    color = if (mixerLocked) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Switch(
                    checked = mixerLocked,
                    onCheckedChange = onToggleMixerLock,
                    modifier = Modifier.semantics {
                        contentDescription = "Mixer Lock"
                        stateDescription = if (mixerLocked) "Locked" else "Unlocked"
                    },
                )
            }
        }
    }
}

@Composable
private fun AudioInputCard(
    input: ObsAudioInput,
    mixerLocked: Boolean,
    audioMetersFlow: StateFlow<Map<String, ObsAudioMeter>>,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onVolumeChangeFinished: () -> Unit,
) {
    val broadcast = LocalBroadcastColors.current
    val faderPos = ObsAudioMath.mulToFaderPos(input.volumeMul)

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = input.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (input.isGlobal) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = "GLOBAL",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = ObsAudioMath.formatDb(input.volumeDb),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = if (input.muted) {
                        broadcast.programRed
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }

            AudioPeakMeter(
                inputName = input.name,
                isMuted = input.muted,
                audioMetersFlow = audioMetersFlow,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconToggleButton(
                    checked = input.muted,
                    onCheckedChange = { onToggleMute() },
                    enabled = !mixerLocked,
                    colors = IconButtonDefaults.iconToggleButtonColors(
                        checkedContainerColor = broadcast.programRed,
                        checkedContentColor = broadcast.onProgramRed,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics {
                            contentDescription = "Mute ${input.name}"
                            stateDescription = if (input.muted) "Muted" else "Unmuted"
                        },
                ) {
                    Icon(
                        imageVector = if (input.muted) {
                            Icons.AutoMirrored.Rounded.VolumeOff
                        } else {
                            Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        contentDescription = null,
                    )
                }

                Slider(
                    value = faderPos,
                    onValueChange = onVolumeChange,
                    onValueChangeFinished = onVolumeChangeFinished,
                    enabled = !mixerLocked,
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            contentDescription = "Volume fader for ${input.name}"
                        },
                )
            }
        }
    }
}

@Composable
private fun AudioPeakMeter(
    inputName: String,
    isMuted: Boolean,
    audioMetersFlow: StateFlow<Map<String, ObsAudioMeter>>,
    modifier: Modifier = Modifier,
) {
    // Collected inside the meter composable so 20 Hz updates only redraw this Canvas.
    val metersMap by audioMetersFlow.collectAsStateWithLifecycle()
    val channels = metersMap[inputName]?.levels?.takeIf { it.isNotEmpty() }
        ?: listOf(ObsMeterChannel(0f, 0f, 0f), ObsMeterChannel(0f, 0f, 0f))

    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val greenColor = Color(0xFF2E7D32)
    val amberColor = Color(0xFFFFB300)
    val redColor = Color(0xFFD32F2F)
    val alphaScale = if (isMuted) 0.35f else 1f

    Canvas(modifier = modifier) {
        val count = channels.size.coerceAtLeast(1)
        val gap = 2.dp.toPx()
        val barHeight = ((size.height - gap * (count - 1)) / count).coerceAtLeast(2f)
        val radius = CornerRadius(2.dp.toPx(), 2.dp.toPx())

        channels.forEachIndexed { index, ch ->
            val top = index * (barHeight + gap)
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, top),
                size = Size(size.width, barHeight),
                cornerRadius = radius,
            )

            val magFrac = ObsAudioMath.mulToMeterFraction(ch.magnitude)
            val peakFrac = ObsAudioMath.mulToMeterFraction(ch.peak)

            if (magFrac > 0f) {
                val greenEnd = 0.667f // -20 dB on [-60, 0] dB scale
                val amberEnd = 0.85f  // -9 dB on [-60, 0] dB scale

                val gWidth = size.width * magFrac.coerceAtMost(greenEnd)
                if (gWidth > 0f) {
                    drawRoundRect(
                        color = greenColor.copy(alpha = alphaScale),
                        topLeft = Offset(0f, top),
                        size = Size(gWidth, barHeight),
                        cornerRadius = radius,
                    )
                }
                if (magFrac > greenEnd) {
                    val startX = size.width * greenEnd
                    val aWidth = size.width * (magFrac.coerceAtMost(amberEnd) - greenEnd)
                    drawRect(
                        color = amberColor.copy(alpha = alphaScale),
                        topLeft = Offset(startX, top),
                        size = Size(aWidth, barHeight),
                    )
                }
                if (magFrac > amberEnd) {
                    val startX = size.width * amberEnd
                    val rWidth = size.width * (magFrac - amberEnd)
                    drawRoundRect(
                        color = redColor.copy(alpha = alphaScale),
                        topLeft = Offset(startX, top),
                        size = Size(rWidth, barHeight),
                        cornerRadius = radius,
                    )
                }
            }

            if (peakFrac > 0.01f) {
                val peakX = (size.width * peakFrac).coerceIn(0f, size.width - 2.dp.toPx())
                val peakColor = when {
                    peakFrac > 0.85f -> redColor
                    peakFrac > 0.667f -> amberColor
                    else -> greenColor
                }.copy(alpha = alphaScale)
                drawRect(
                    color = peakColor,
                    topLeft = Offset(peakX, top),
                    size = Size(2.dp.toPx(), barHeight),
                )
            }
        }
    }
}

private val previewAudioInputs = listOf(
    ObsAudioInput(
        name = "Mic/Aux",
        volumeMul = 0.512f,
        volumeDb = -5.8f,
        muted = false,
        isGlobal = true,
        inProgramScene = false,
    ),
    ObsAudioInput(
        name = "Stage Video Playback",
        volumeMul = 0.125f,
        volumeDb = -18.1f,
        muted = true,
        isGlobal = false,
        inProgramScene = true,
    ),
    ObsAudioInput(
        name = "Break Music",
        volumeMul = 0.343f,
        volumeDb = -9.3f,
        muted = false,
        isGlobal = false,
        inProgramScene = false,
    ),
)

private val previewAudioMeters = mapOf(
    "Mic/Aux" to ObsAudioMeter(
        name = "Mic/Aux",
        levels = listOf(
            ObsMeterChannel(magnitude = 0.25f, peak = 0.45f, inputPeak = 0.5f),
            ObsMeterChannel(magnitude = 0.18f, peak = 0.38f, inputPeak = 0.42f),
        ),
    ),
    "Stage Video Playback" to ObsAudioMeter(
        name = "Stage Video Playback",
        levels = listOf(
            ObsMeterChannel(magnitude = 0.08f, peak = 0.14f, inputPeak = 0.2f),
            ObsMeterChannel(magnitude = 0.08f, peak = 0.14f, inputPeak = 0.2f),
        ),
    ),
)

@Preview(name = "Audio Mixer Light", showBackground = true)
@Preview(name = "Audio Mixer Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AudioMixerActivePreview() {
    ObsControlTheme(dynamicColor = false) {
        AudioMixerPane(
            state = ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "192.168.1.50:4455",
                errorMessage = null,
                scenes = emptyList(),
                programScene = "Main Camera",
                previewScene = null,
                studioModeEnabled = false,
                transitions = emptyList(),
                currentTransition = null,
                activeEditScene = "Main Camera",
                sceneItems = emptyList(),
                audioInputs = previewAudioInputs,
                sceneCollections = emptyList(),
                currentSceneCollection = null,
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(previewAudioMeters),
            onOpenConnect = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
        )
    }
}

@Preview(name = "Audio Mixer Locked Light", showBackground = true)
@Preview(name = "Audio Mixer Locked Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AudioMixerLockedPreview() {
    ObsControlTheme(dynamicColor = false) {
        AudioMixerPane(
            state = ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "192.168.1.50:4455",
                errorMessage = null,
                scenes = emptyList(),
                programScene = "Main Camera",
                previewScene = null,
                studioModeEnabled = false,
                transitions = emptyList(),
                currentTransition = null,
                activeEditScene = "Main Camera",
                sceneItems = emptyList(),
                audioInputs = previewAudioInputs,
                sceneCollections = emptyList(),
                currentSceneCollection = null,
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(previewAudioMeters),
            onOpenConnect = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            initialShowAll = true,
            initialMixerLocked = true,
        )
    }
}
