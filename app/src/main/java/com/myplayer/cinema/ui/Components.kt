package com.myplayer.cinema.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myplayer.cinema.CinemaViewModel
import com.myplayer.cinema.data.CAPTION_MODES
import com.myplayer.cinema.data.captionMode
import com.myplayer.cinema.media.CaptionModelInfo
import com.myplayer.cinema.media.CaptionModels
import com.myplayer.cinema.util.formatMegabytes

val CinemaBgBrush = Brush.verticalGradient(
    listOf(Color(0xFF1A1C20), Color(0xFF0A0B0D), Color(0xFF0D0E11)),
)

/** The near-black radial ground with two soft ambient glows. */
fun Modifier.cinemaBackground(): Modifier = this
    .background(CinemaBgBrush)
    .then(
        Modifier.drawBehind {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x24BECDE1), Color.Transparent),
                    center = Offset(size.width * 0.08f, -size.height * 0.04f),
                    radius = size.width * 1.15f,
                ),
                radius = size.width * 1.15f,
                center = Offset(size.width * 0.08f, -size.height * 0.04f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x1AAD917F), Color.Transparent),
                    center = Offset(size.width * 0.96f, size.height * 1.06f),
                    radius = size.width * 1.05f,
                ),
                radius = size.width * 1.05f,
                center = Offset(size.width * 0.96f, size.height * 1.06f),
            )
        },
    )

@Composable
fun IconBtn(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    tint: Color = CinemaColors.Ink,
) {
    Box(
        modifier = modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(if (active) CinemaColors.Accent else Color.White.copy(alpha = 0.07f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) CinemaColors.OnAccent else if (enabled) tint else CinemaColors.Faint,
            modifier = Modifier.size(21.dp),
        )
    }
}

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val background = when {
        !enabled -> Color.White.copy(alpha = 0.06f)
        primary && danger -> CinemaColors.Danger
        primary -> CinemaColors.Accent
        danger -> CinemaColors.Danger.copy(alpha = 0.16f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val foreground = when {
        !enabled -> CinemaColors.Faint
        primary && danger -> Color(0xFF1A0505)
        primary -> CinemaColors.OnAccent
        danger -> CinemaColors.Danger
        else -> CinemaColors.Ink
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = foreground,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
fun OptionChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (selected) CinemaColors.Accent else Color.White.copy(alpha = 0.07f))
            .then(if (selected) Modifier else Modifier.border(1.dp, CinemaColors.Hair, shape))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (selected) CinemaColors.OnAccent else CinemaColors.InkDim,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OptionChips(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((value, label) in options) {
            OptionChip(text = label, selected = value == selected, onClick = { onSelect(value) })
        }
    }
}

@Composable
fun SegmentedOptions(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
        Text(
            text = label.uppercase(),
            color = CinemaColors.Muted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.9.sp,
            modifier = Modifier.padding(bottom = 8.dp, start = 2.dp),
        )
        OptionChips(options = options, selected = selected, onSelect = onSelect)
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * One-tap dropdown selector used for subtitle and live-caption options.
 * Shows the current value in a compact row and opens a dark menu of choices.
 */
@Composable
fun DropdownSettingRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selected }?.second ?: selected
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Color.White.copy(alpha = 0.05f))
                .clickable { expanded = true }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label.uppercase(),
                color = CinemaColors.Muted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = selectedLabel,
                color = CinemaColors.Ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = "Change ${label.lowercase()}",
                tint = CinemaColors.InkDim,
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 200.dp),
            shape = RoundedCornerShape(14.dp),
            containerColor = CinemaColors.SurfaceHigh,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, CinemaColors.HairStrong),
        ) {
            for ((value, text) in options) {
                val isSelected = value == selected
                DropdownMenuItem(
                    text = {
                        Text(
                            text = text,
                            color = if (isSelected) CinemaColors.Ink else CinemaColors.InkDim,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Selected",
                                tint = CinemaColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                )
            }
        }
    }
}

@Composable
fun ToggleSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = CinemaColors.OnAccent,
            checkedTrackColor = CinemaColors.Accent,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = CinemaColors.InkDim,
            uncheckedTrackColor = Color.White.copy(alpha = 0.12f),
            uncheckedBorderColor = CinemaColors.HairStrong,
        ),
    )
}

@Composable
fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        Text(
            text = title.uppercase(),
            color = CinemaColors.Muted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.1.sp,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        content()
    }
}

@Composable
fun GlassGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.055f))
            .border(1.dp, CinemaColors.Hair, shape),
        content = content,
    )
}

@Composable
fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String = "",
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = CinemaColors.InkDim, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = CinemaColors.Ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = CinemaColors.Muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            content = trailing,
        )
    }
}

@Composable
fun SettingHint(text: String) {
    if (text.isBlank()) return
    Text(
        text = text,
        color = CinemaColors.Muted,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun SheetHeader(title: String, onClose: (() -> Unit)? = null, closeEnabled: Boolean = true) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 0.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = CinemaColors.Ink,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (onClose != null) {
            IconButton(onClick = onClose, enabled = closeEnabled) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close",
                    tint = if (closeEnabled) CinemaColors.InkDim else CinemaColors.Faint,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CinemaSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = Color(0xFF16181C),
        contentColor = CinemaColors.Ink,
        scrimColor = Color(0x99000000),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.22f)),
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp),
            content = content,
        )
    }
}

@Composable
fun StatusPill(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xEB1B1D21))
            .border(1.dp, CinemaColors.HairStrong, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = CinemaColors.Ink,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

/** Caption mode/model controls shared by the library Settings sheet and the player sheet. */
@Composable
fun CaptionControls(
    vm: CinemaViewModel,
    stateText: String,
    modifier: Modifier = Modifier,
) {
    val config = vm.settings.captionSettings
    val status = vm.captions.status
    val download = vm.captions.download
    val info = vm.captions.modelInfo(config.model)
    val models: List<CaptionModelInfo> = status?.models
        ?: CaptionModels.all.map {
            CaptionModelInfo(it.id, it.label, it.note, it.approxMb, vm.captions.modelInstalled(it.id))
        }
    val mode = captionMode(config.mode)

    LaunchedEffect(Unit) { vm.captions.refreshStatus() }

    val hint = when {
        status != null && !status.available -> status.reason ?: ""
        mode.value == "ja" || mode.value == "ko" -> "Tip: the Accurate model is much better at Japanese and Korean."
        else -> ""
    }
    val needsModel = info != null && !info.installed

    GlassGroup(modifier = modifier) {
        SettingRow(
            icon = Icons.Rounded.Subtitles,
            title = "Live captions",
            subtitle = stateText,
        )
        Column(Modifier.padding(horizontal = 12.dp)) {
            Spacer(Modifier.height(2.dp))
            DropdownSettingRow(
                label = "Language",
                options = CAPTION_MODES.map { it.value to it.label },
                selected = config.mode,
                onSelect = { value -> vm.updateCaptionSettings { it.copy(mode = value) } },
            )
            Spacer(Modifier.height(8.dp))
            DropdownSettingRow(
                label = "Model",
                options = models.map { it.id to (it.label + if (it.installed) " \u2713" else "") },
                selected = config.model,
                onSelect = { value -> vm.updateCaptionSettings { it.copy(model = value) } },
            )
            if (hint.isNotBlank()) {
                Text(
                    text = hint,
                    color = CinemaColors.Muted,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            if (download != null) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (download.total > 0) {
                            val percent = ((download.received.toFloat() / download.total.toFloat()) * 100f)
                                .coerceIn(0f, 100f).toInt()
                            "Downloading ${formatMegabytes(download.received)} of ${formatMegabytes(download.total)} \u00B7 $percent%"
                        } else {
                            "Downloading\u2026 ${formatMegabytes(download.received)}"
                        },
                        color = CinemaColors.InkDim,
                        fontSize = 11.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    PillButton(text = "Cancel", onClick = { vm.captions.cancelDownload() })
                }
                Spacer(Modifier.height(8.dp))
                if (download.total > 0) {
                    LinearProgressIndicator(
                        progress = { (download.received.toFloat() / download.total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = CinemaColors.Accent,
                        trackColor = Color.White.copy(alpha = 0.1f),
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = CinemaColors.Accent,
                        trackColor = Color.White.copy(alpha = 0.1f),
                    )
                }
                Spacer(Modifier.height(6.dp))
            } else if (needsModel && info != null) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "One-time download of about ${info.approxMb} MB. Captions then work offline.",
                        color = CinemaColors.Muted,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    PillButton(text = "Download", onClick = { vm.captions.downloadModel(config.model) })
                }
                Spacer(Modifier.height(4.dp))
            }
            if (vm.captions.lastError.isNotBlank() && download == null) {
                Text(
                    text = vm.captions.lastError,
                    color = CinemaColors.Danger,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}
