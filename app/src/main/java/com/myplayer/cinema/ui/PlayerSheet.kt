package com.myplayer.cinema.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myplayer.cinema.CinemaViewModel
import com.myplayer.cinema.data.SUBTITLE_POSITIONS
import com.myplayer.cinema.data.SUBTITLE_SIZES

data class AudioOption(
    val index: Int,
    val label: String,
    val selected: Boolean,
)

data class SubtitleOption(
    val index: Int,
    val label: String,
    val selected: Boolean,
)

val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

fun speedLabel(value: Float): String =
    if (value == 1f) "Normal" else "${if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString().trimEnd('0').trimEnd('.')}x"

@Composable
fun PlaybackSheet(
    vm: CinemaViewModel,
    mode: String,
    onDismiss: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    audioOptions: List<AudioOption>,
    onSelectAudio: (AudioOption) -> Unit,
    subtitleOptions: List<SubtitleOption>,
    onSelectSubtitle: (SubtitleOption) -> Unit,
    onPickSubtitle: () -> Unit,
    onClearSubtitle: () -> Unit,
    hasFileSubtitle: Boolean,
    subtitleName: String,
    subtitleCount: Int,
    captionStateText: String,
) {
    val settings = vm.settings
    val showAll = mode == "all"
    CinemaSheet(onDismiss = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
        ) {
            SheetHeader(
                title = when (mode) {
                    "speed" -> "Playback speed"
                    "audio" -> "Audio track"
                    "subtitles" -> "Subtitles"
                    else -> "Playback"
                },
                onClose = onDismiss,
            )

            if (showAll || mode == "speed") {
                SettingsSection("Speed") {
                    GlassGroup {
                        Column(Modifier.padding(14.dp)) {
                            OptionChips(
                                options = PLAYBACK_SPEEDS.map { it.toString() to speedLabel(it) },
                                selected = settings.speed.toString(),
                                onSelect = { value -> value.toFloatOrNull()?.let(onSelectSpeed) },
                            )
                        }
                    }
                }
            }

            if (showAll || mode == "audio") {
                SettingsSection("Audio") {
                    GlassGroup {
                        if (audioOptions.isEmpty()) {
                            Text(
                                text = "This video has one audio track, or its tracks are still loading.",
                                color = CinemaColors.Muted,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(16.dp),
                            )
                        } else {
                            audioOptions.forEachIndexed { index, option ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectAudio(option) }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.06f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Rounded.MusicNote,
                                            contentDescription = null,
                                            tint = CinemaColors.InkDim,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        text = option.label,
                                        color = CinemaColors.Ink,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (option.selected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (option.selected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = "Selected",
                                            tint = CinemaColors.Accent,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                if (index != audioOptions.lastIndex) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(CinemaColors.Hair),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (showAll || mode == "subtitles") {
                val subtitleGroup: @Composable () -> Unit = {
                    SubtitleSettingsGroup(
                        vm = vm,
                        subtitleOptions = subtitleOptions,
                        hasFileSubtitle = hasFileSubtitle,
                        subtitleName = subtitleName,
                        subtitleCount = subtitleCount,
                        onPickSubtitle = onPickSubtitle,
                        onSelectSubtitle = onSelectSubtitle,
                        onClearSubtitle = onClearSubtitle,
                    )
                }
                if (showAll) {
                    SettingsSection("Subtitles") { subtitleGroup() }
                } else {
                    // The sheet header already says "Subtitles", so skip the second heading.
                    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) { subtitleGroup() }
                }
                CaptionControls(vm = vm, stateText = captionStateText)
            }

            if (showAll) {
                Spacer(Modifier.height(18.dp))
                GlassGroup {
                    SettingRow(
                        icon = Icons.Rounded.VolumeUp,
                        title = "Volume above 100%",
                        subtitle = "Lets the volume go up to 150%. Very loud audio can distort.",
                        trailing = {
                            ToggleSwitch(
                                checked = settings.volumeBoost,
                                onCheckedChange = { checked ->
                                    vm.updateSettings { current ->
                                        current.copy(volumeBoost = checked)
                                    }
                                },
                            )
                        },
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun SubtitleSettingsGroup(
    vm: CinemaViewModel,
    subtitleOptions: List<SubtitleOption>,
    hasFileSubtitle: Boolean,
    subtitleName: String,
    subtitleCount: Int,
    onPickSubtitle: () -> Unit,
    onSelectSubtitle: (SubtitleOption) -> Unit,
    onClearSubtitle: () -> Unit,
) {
    val subtitleSettings = vm.settings.subtitleSettings
    val embeddedSelected = subtitleOptions.any { it.selected }
    GlassGroup {
        // External sidecar file picker.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onPickSubtitle)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.FolderOpen,
                contentDescription = null,
                tint = CinemaColors.InkDim,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (hasFileSubtitle) "Change subtitle file" else "Load subtitle file",
                color = CinemaColors.Ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = ".srt / .vtt",
                color = CinemaColors.Muted,
                fontSize = 10.5.sp,
            )
        }

        if (subtitleOptions.isNotEmpty()) {
            SheetDivider()
            subtitleOptions.forEachIndexed { index, option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectSubtitle(option) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = option.label,
                        color = if (option.selected) CinemaColors.Ink else CinemaColors.InkDim,
                        fontSize = 12.5.sp,
                        fontWeight = if (option.selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (option.selected) {
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = CinemaColors.Accent,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
                if (index != subtitleOptions.lastIndex) SheetDivider()
            }
        }

        if (hasFileSubtitle) {
            SheetDivider()
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Subtitles,
                    contentDescription = null,
                    tint = CinemaColors.InkDim,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = subtitleName.ifBlank { "Subtitles loaded" },
                    color = CinemaColors.Ink,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "$subtitleCount lines",
                    color = CinemaColors.Muted,
                    fontSize = 10.5.sp,
                )
            }
        }

        if (hasFileSubtitle || embeddedSelected) {
            SheetDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClearSubtitle)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = null,
                    tint = CinemaColors.Danger,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Turn off subtitles",
                    color = CinemaColors.Danger,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        SheetDivider()
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            CompactChoiceRow(
                label = "Position",
                options = SUBTITLE_POSITIONS,
                selected = subtitleSettings.position,
                onSelect = { value ->
                    vm.updateSettings { it.copy(subtitleSettings = it.subtitleSettings.copy(position = value)) }
                },
            )
            Spacer(Modifier.height(7.dp))
            CompactChoiceRow(
                label = "Size",
                options = SUBTITLE_SIZES,
                selected = subtitleSettings.size,
                onSelect = { value ->
                    vm.updateSettings { it.copy(subtitleSettings = it.subtitleSettings.copy(size = value)) }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label.uppercase(),
            color = CinemaColors.Muted,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            modifier = Modifier.width(58.dp),
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for ((value, text) in options) {
                CompactChip(text = text, selected = value == selected, onClick = { onSelect(value) })
            }
        }
    }
}

@Composable
private fun CompactChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) CinemaColors.Accent else Color.White.copy(alpha = 0.07f))
            .then(if (selected) Modifier else Modifier.border(1.dp, CinemaColors.Hair, shape))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (selected) CinemaColors.OnAccent else CinemaColors.InkDim,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun SheetDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(CinemaColors.Hair))
}
