package com.myplayer.cinema.ui

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myplayer.cinema.BuildConfig
import com.myplayer.cinema.CinemaViewModel
import com.myplayer.cinema.R
import com.myplayer.cinema.data.FolderGroup
import com.myplayer.cinema.data.FolderInfo
import com.myplayer.cinema.data.LibraryLogic
import com.myplayer.cinema.data.ResumeEntry
import com.myplayer.cinema.data.SUBTITLE_POSITIONS
import com.myplayer.cinema.data.SUBTITLE_SIZES
import com.myplayer.cinema.data.Settings
import com.myplayer.cinema.data.UpdateRelease
import com.myplayer.cinema.data.VideoItem
import com.myplayer.cinema.data.captionMode
import com.myplayer.cinema.util.cleanReleaseNotes
import com.myplayer.cinema.util.formatMegabytes
import com.myplayer.cinema.util.timeText
import kotlinx.coroutines.delay

private data class PendingDelete(
    val ids: List<String>,
    val documents: List<VideoItem>,
)

@Composable
fun LibraryScreen(vm: CinemaViewModel) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<PendingDelete?>(null) }
    var permissionAsked by remember { mutableStateOf(false) }

    val mediaPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        vm.onPermissionResult(result.values.any { it })
    }
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) vm.addFolder(uri)
    }
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val pending = pendingDelete
        pendingDelete = null
        selected = emptySet()
        selecting = false
        if (pending != null) {
            vm.onSystemDeleteResult(pending.ids, pending.documents, result.resultCode == Activity.RESULT_OK)
        }
    }

    LaunchedEffect(vm.needsPermission) {
        if (vm.needsPermission && !permissionAsked) {
            permissionAsked = true
            permissionLauncher.launch(mediaPermissions)
        }
    }
    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            delay(120)
            runCatching { focusRequester.requestFocus() }
        }
    }
    LaunchedEffect(vm.statusKey) {
        val key = vm.statusKey
        if (key > 0) {
            delay(2400)
            vm.clearStatus(key)
        }
    }
    LaunchedEffect(vm.updateUi.sheetOpen) {
        if (vm.updateUi.sheetOpen) settingsOpen = false
    }
    LaunchedEffect(vm.videos) {
        if (selected.isNotEmpty()) {
            val stillThere = selected.filter { id -> vm.videos.any { it.id == id } }.toSet()
            if (stillThere != selected) selected = stillThere
        }
    }

    BackHandler(enabled = selecting) {
        selecting = false
        selected = emptySet()
    }
    BackHandler(enabled = !selecting && searchOpen) {
        searchOpen = false
        query = ""
        focusManager.clearFocus()
    }

    val filtered = remember(vm.videos, query) { LibraryLogic.filter(vm.videos, query) }
    val continueItems = remember(filtered, vm.resumeMap, query) {
        if (query.isBlank()) LibraryLogic.continueWatching(filtered, vm.resumeMap) else emptyList()
    }
    val groups = remember(filtered) { LibraryLogic.groupByFolder(filtered) }
    val release = vm.visibleRelease()

    fun closeSelection() {
        selecting = false
        selected = emptySet()
    }

    fun toggleSelection(id: String) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun onCardLongClick(item: VideoItem) {
        // Long-press enters selection mode and selects the pressed card. The mode
        // stays active until it is closed explicitly, so a tap can never launch a
        // video while the selection bar is showing.
        selecting = true
        toggleSelection(item.id)
    }

    fun shareSelected() {
        if (selected.isEmpty()) return
        val items = vm.videos.filter { it.id in selected }
        val activity = context.findActivity()
        if (activity == null) {
            vm.showStatus("Sharing is unavailable right now.")
        } else {
            runCatching { vm.repo.shareVideos(activity, items) }
                .onFailure { vm.showStatus(it.message ?: "These videos cannot be shared.") }
        }
        closeSelection()
    }

    fun startDelete() {
        if (selected.isEmpty()) {
            confirmOpen = false
            return
        }
        val items = vm.videos.filter { it.id in selected }
        val media = items.filter { item ->
            runCatching { Uri.parse(item.uri).authority == MediaStore.AUTHORITY }.getOrDefault(false)
        }
        val documents = items.filter { item -> media.none { it.id == item.id } }
        if (media.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val sender = vm.repo.mediaDeleteRequest(media)
            if (sender != null) {
                pendingDelete = PendingDelete(media.map { it.id }, documents)
                confirmOpen = false
                deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                return
            }
        }
        confirmOpen = false
        closeSelection()
        vm.deleteDirect(items)
    }

    Box(Modifier.fillMaxSize().cinemaBackground()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            if (selecting) {
                SelectionBar(
                    count = selected.size,
                    onClose = { closeSelection() },
                    onShare = { shareSelected() },
                    onDelete = { confirmOpen = true },
                )
            } else {
                LibraryTopBar(
                    searchOpen = searchOpen,
                    onSearch = {
                        searchOpen = !searchOpen
                        if (!searchOpen) {
                            query = ""
                            focusManager.clearFocus()
                        }
                    },
                    onSettings = { settingsOpen = true },
                )
                if (release != null) {
                    UpdateBar(
                        release = release,
                        onUpdate = { vm.openUpdateSheet() },
                        onDismiss = { vm.dismissUpdate() },
                    )
                }
                if (searchOpen) {
                    SearchBar(
                        query = query,
                        onQueryChange = { query = it },
                        focusRequester = focusRequester,
                        onClose = {
                            searchOpen = false
                            query = ""
                            focusManager.clearFocus()
                        },
                    )
                }
            }

            LibraryContent(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                vm = vm,
                filtered = filtered,
                continueItems = continueItems,
                groups = groups,
                query = query,
                selecting = selecting,
                selected = selected,
                onOpen = { item, queue -> vm.play(item, queue) },
                onToggleSelect = { id -> toggleSelection(id) },
                onLongSelect = ::onCardLongClick,
                onRequestPermission = { permissionLauncher.launch(mediaPermissions) },
                onAddFolder = { folderLauncher.launch(null) },
            )
        }

        if (vm.status.isNotBlank()) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, bottom = 22.dp),
            ) {
                StatusPill(vm.status)
            }
        }
    }

    if (settingsOpen) {
        SettingsSheet(
            vm = vm,
            onDismiss = { settingsOpen = false },
            onAddFolder = {
                settingsOpen = false
                folderLauncher.launch(null)
            },
        )
    }

    if (vm.updateUi.sheetOpen) {
        val release = vm.updateUi.result?.release
        if (release != null) {
            UpdateSheet(
                vm = vm,
                release = release,
                onDismiss = { vm.closeUpdateSheet() },
            )
        }
    }

    if (confirmOpen && selected.isNotEmpty()) {
        CinemaSheet(onDismiss = { confirmOpen = false }) {
            SheetHeader("Delete videos?", onClose = { confirmOpen = false })
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text(
                    text = if (selected.size == 1) {
                        "1 video will be removed from this device. This can't be undone."
                    } else {
                        "${selected.size} videos will be removed from this device. This can't be undone."
                    },
                    color = CinemaColors.InkDim,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(
                        text = "Cancel",
                        onClick = { confirmOpen = false },
                        modifier = Modifier.weight(1f).height(46.dp),
                    )
                    PillButton(
                        text = "Delete",
                        onClick = { startDelete() },
                        primary = true,
                        danger = true,
                        icon = Icons.Rounded.Delete,
                        modifier = Modifier.weight(1f).height(46.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }

}

@Composable
private fun LibraryTopBar(searchOpen: Boolean, onSearch: () -> Unit, onSettings: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "MyCinema",
            color = CinemaColors.Ink,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
            modifier = Modifier.weight(1f),
        )
        IconBtn(
            icon = Icons.Rounded.Search,
            contentDescription = "Search videos",
            onClick = onSearch,
            active = searchOpen,
        )
        Spacer(Modifier.width(8.dp))
        IconBtn(
            icon = Icons.Rounded.Settings,
            contentDescription = "Settings",
            onClick = onSettings,
        )
    }
}

@Composable
private fun SelectionBar(count: Int, onClose: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(icon = Icons.Rounded.Close, contentDescription = "Cancel selection", onClick = onClose)
        Spacer(Modifier.width(10.dp))
        Text(
            text = if (count == 0) "Select videos" else "$count selected",
            color = CinemaColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        PillButton(text = "Share", onClick = onShare, enabled = count > 0, icon = Icons.Rounded.Share)
        Spacer(Modifier.width(6.dp))
        PillButton(text = "Delete", onClick = onDelete, enabled = count > 0, danger = true, icon = Icons.Rounded.Delete)
    }
}

@Composable
private fun UpdateBar(release: UpdateRelease, onUpdate: () -> Unit, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, CinemaColors.Hair, shape)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Download, contentDescription = null, tint = CinemaColors.InkDim, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Update available", color = CinemaColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = "Version ${release.version} is ready",
                color = CinemaColors.Muted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        PillButton(text = "Update", onClick = onUpdate, primary = true)
        Spacer(Modifier.width(2.dp))
        IconBtn(
            icon = Icons.Rounded.Close,
            contentDescription = "Dismiss update",
            onClick = onDismiss,
            modifier = Modifier.size(38.dp),
        )
    }
}

@Composable
private fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(shape)
                .background(Color.White.copy(alpha = 0.07f))
                .border(1.dp, CinemaColors.Hair, shape)
                .padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = CinemaColors.Muted,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                if (query.isEmpty()) {
                    Text("Search videos", color = CinemaColors.Muted, fontSize = 14.sp)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = CinemaColors.Ink, fontSize = 14.sp),
                    cursorBrush = SolidColor(CinemaColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {}),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .clickable { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Clear search", tint = CinemaColors.Muted, modifier = Modifier.size(16.dp))
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "Cancel",
            color = CinemaColors.InkDim,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClose)
                .padding(horizontal = 8.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun LibraryContent(
    modifier: Modifier,
    vm: CinemaViewModel,
    filtered: List<VideoItem>,
    continueItems: List<VideoItem>,
    groups: List<FolderGroup>,
    query: String,
    selecting: Boolean,
    selected: Set<String>,
    onOpen: (VideoItem, List<VideoItem>) -> Unit,
    onToggleSelect: (String) -> Unit,
    onLongSelect: (VideoItem) -> Unit,
    onRequestPermission: () -> Unit,
    onAddFolder: () -> Unit,
) {
    if (vm.loading && !vm.loaded) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = CinemaColors.Accent, strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
                Spacer(Modifier.height(14.dp))
                Text("Scanning your videos\u2026", color = CinemaColors.Muted, fontSize = 13.sp)
            }
        }
        return
    }

    if (filtered.isEmpty()) {
        EmptyState(
            modifier = modifier,
            searching = query.isNotBlank(),
            needsPermission = vm.needsPermission,
            onRequestPermission = onRequestPermission,
            onAddFolder = onAddFolder,
        )
        return
    }

    LazyColumn(modifier = modifier, contentPadding = PaddingValues(bottom = 28.dp)) {
        if (continueItems.isNotEmpty()) {
            item(key = "shelf:continue") {
                Shelf(
                    title = "Continue watching",
                    subtitle = "Pick up where you stopped",
                    count = "${continueItems.size}",
                    items = continueItems,
                    queue = continueItems,
                    vm = vm,
                    selecting = selecting,
                    selected = selected,
                    onOpen = onOpen,
                    onToggleSelect = onToggleSelect,
                    onLongSelect = onLongSelect,
                )
            }
        }
        for (group in groups) {
            item(key = "shelf:${group.folder}") {
                Shelf(
                    title = group.title,
                    subtitle = group.path,
                    count = "${group.items.size} ${if (group.items.size == 1) "VIDEO" else "VIDEOS"}",
                    items = group.items,
                    queue = group.items,
                    vm = vm,
                    selecting = selecting,
                    selected = selected,
                    onOpen = onOpen,
                    onToggleSelect = onToggleSelect,
                    onLongSelect = onLongSelect,
                )
            }
        }
    }
}

@Composable
private fun Shelf(
    title: String,
    subtitle: String,
    count: String,
    items: List<VideoItem>,
    queue: List<VideoItem>,
    vm: CinemaViewModel,
    selecting: Boolean,
    selected: Set<String>,
    onOpen: (VideoItem, List<VideoItem>) -> Unit,
    onToggleSelect: (String) -> Unit,
    onLongSelect: (VideoItem) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = CinemaColors.Ink,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = CinemaColors.Muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Text(
                text = count,
                color = CinemaColors.Muted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 8.dp, bottom = 2.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(items, key = { it.id }) { item ->
                VideoCard(
                    item = item,
                    duration = LibraryLogic.durationOf(item, vm.durations),
                    resume = vm.resumeMap[item.id],
                    selecting = selecting,
                    selected = item.id in selected,
                    thumbnail = { vm.repo.thumbnail(item) },
                    onClick = {
                        if (selecting) onToggleSelect(item.id) else onOpen(item, queue)
                    },
                    onLongClick = { onLongSelect(item) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoCard(
    item: VideoItem,
    duration: Double,
    resume: ResumeEntry?,
    selecting: Boolean,
    selected: Boolean,
    thumbnail: suspend () -> ImageBitmap?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val image by produceState<ImageBitmap?>(initialValue = null, key1 = item.id) {
        value = runCatching { thumbnail() }.getOrNull()
    }
    val posterShape = RoundedCornerShape(16.dp)
    val leftText = when {
        duration > 0 && resume != null -> "${timeText(duration)} \u00B7 ${timeText((resume.duration - resume.position).coerceAtLeast(0.0))} left"
        duration > 0 -> timeText(duration)
        resume != null -> "${timeText((resume.duration - resume.position).coerceAtLeast(0.0))} left"
        else -> ""
    }

    Column(
        modifier = Modifier
            .width(214.dp)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(posterShape)
                .background(Color(0xFF17191D))
                .border(1.dp, if (selected) CinemaColors.Accent else CinemaColors.Hair, posterShape),
        ) {
            if (image != null) {
                Image(
                    bitmap = image!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.linearGradient(listOf(Color(0xFF232730), Color(0xFF14161A)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.22f),
                        modifier = Modifier.size(38.dp),
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))),
            )
            if (leftText.isNotBlank()) {
                Text(
                    text = leftText,
                    color = Color.White,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (resume != null && resume.duration > 0) {
                LinearProgressIndicator(
                    progress = { (resume.position / resume.duration).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                    color = CinemaColors.Accent,
                    trackColor = Color.White.copy(alpha = 0.22f),
                )
            }
            if (selecting) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (selected) CinemaColors.Accent else Color.Black.copy(alpha = 0.45f))
                        .border(1.5.dp, if (selected) CinemaColors.Accent else Color.White.copy(alpha = 0.7f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = CinemaColors.OnAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = item.title,
            color = CinemaColors.Ink,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun EmptyState(
    modifier: Modifier,
    searching: Boolean,
    needsPermission: Boolean,
    onRequestPermission: () -> Unit,
    onAddFolder: () -> Unit,
) {
    Column(
        modifier = modifier.padding(horizontal = 34.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, CinemaColors.Hair, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (searching) Icons.Rounded.Search else Icons.Rounded.Movie,
                contentDescription = null,
                tint = CinemaColors.InkDim,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = when {
                searching -> "No videos match your search"
                needsPermission -> "Your movie library starts here"
                else -> "Nothing here yet"
            },
            color = CinemaColors.Ink,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = when {
                searching -> "Try a different title or folder name."
                needsPermission -> "Allow MyCinema to read videos on this device, then add folders to build your library."
                else -> "Add a folder from Settings to grow your library."
            },
            color = CinemaColors.Muted,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
        )
        if (!searching) {
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (needsPermission) {
                    PillButton(text = "Allow video access", onClick = onRequestPermission, primary = true)
                }
                PillButton(
                    text = "Add folder",
                    onClick = onAddFolder,
                    primary = !needsPermission,
                    icon = Icons.Rounded.Add,
                )
            }
        }
    }
}

private fun subtitlePositionLabel(value: String): String =
    SUBTITLE_POSITIONS.firstOrNull { it.first == value }?.second ?: "Bottom"

private fun subtitleSizeLabel(value: String): String =
    SUBTITLE_SIZES.firstOrNull { it.first == value }?.second ?: "Medium"

private fun libraryCaptionState(vm: CinemaViewModel): String {
    val config = vm.settings.captionSettings
    if (config.mode == "off") return "Off"
    val status = vm.captions.status ?: return "Checking\u2026"
    if (!status.available) return status.reason ?: "Unavailable right now"
    val mode = captionMode(config.mode)
    val info = vm.captions.modelInfo(config.model)
    if (info != null && !info.installed) return "${mode.label} \u00B7 model needs download"
    return "${mode.label} \u00B7 starts with videos"
}

private fun updateStatusLine(vm: CinemaViewModel): String {
    val result = vm.updateUi.result
    val release = result?.release
    return when {
        vm.updateUi.checking -> "Checking for updates\u2026"
        result == null -> "Version ${BuildConfig.VERSION_NAME}"
        result.available && release != null -> "Version ${release.version} is available"
        !result.ok && !result.error.isNullOrBlank() -> result.error
        else -> "Version ${BuildConfig.VERSION_NAME} \u00B7 Up to date"
    }
}

@Composable
private fun SettingsSheet(vm: CinemaViewModel, onDismiss: () -> Unit, onAddFolder: () -> Unit) {
    val settings = vm.settings
    CinemaSheet(onDismiss = onDismiss) {
        SheetHeader("Settings", onClose = onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(top = 4.dp),
        ) {
            SettingsSection("Library") {
                GlassGroup {
                    SettingRow(
                        icon = Icons.Rounded.Folder,
                        title = "Video folders",
                        subtitle = "Choose where MyCinema looks for videos",
                        trailing = { PillButton("Add folder", onAddFolder) },
                    )
                    if (vm.folders.isNotEmpty()) {
                        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
                            for (folder in vm.folders) {
                                FolderChip(folder = folder, onRemove = { vm.removeFolder(folder.id) })
                            }
                        }
                    }
                    HorizontalDivider(color = CinemaColors.Hair, modifier = Modifier.padding(horizontal = 14.dp))
                    SettingRow(
                        icon = Icons.Rounded.Refresh,
                        title = "Refresh library",
                        subtitle = "Scan your folders for new videos",
                        trailing = {
                            PillButton(
                                text = if (vm.loading) "Scanning\u2026" else "Refresh",
                                onClick = { vm.refresh() },
                                enabled = !vm.loading,
                            )
                        },
                    )
                }
            }

            SettingsSection("Playback") {
                GlassGroup {
                    SettingRow(
                        icon = Icons.Rounded.PlayCircle,
                        title = "Tap to play or pause",
                        subtitle = "A single tap on the video toggles playback instead of showing the controls",
                        trailing = {
                            ToggleSwitch(
                                checked = settings.tapToToggle,
                                onCheckedChange = { checked ->
                                    vm.updateSettings { it.copy(tapToToggle = checked) }
                                    vm.showStatus(if (checked) "Tap video to play or pause." else "Tap video to show controls.")
                                },
                            )
                        },
                    )
                }
            }

            SettingsSection("Captions") {
                GlassGroup {
                    SettingRow(
                        icon = Icons.Rounded.Subtitles,
                        title = "Subtitle appearance",
                        subtitle = "${subtitlePositionLabel(settings.subtitleSettings.position)} \u00B7 ${subtitleSizeLabel(settings.subtitleSettings.size)}",
                    )
                    SegmentedOptions(
                        label = "Position",
                        options = SUBTITLE_POSITIONS,
                        selected = settings.subtitleSettings.position,
                        onSelect = { value ->
                            vm.updateSettings { it.copy(subtitleSettings = it.subtitleSettings.copy(position = value)) }
                        },
                    )
                    SegmentedOptions(
                        label = "Text size",
                        options = SUBTITLE_SIZES,
                        selected = settings.subtitleSettings.size,
                        onSelect = { value ->
                            vm.updateSettings { it.copy(subtitleSettings = it.subtitleSettings.copy(size = value)) }
                        },
                    )
                }
                Spacer(Modifier.height(10.dp))
                CaptionControls(vm = vm, stateText = libraryCaptionState(vm))
            }

            SettingsSection("App") {
                GlassGroup {
                    SettingRow(
                        icon = Icons.Rounded.Download,
                        title = "App updates",
                        subtitle = updateStatusLine(vm),
                        trailing = {
                            PillButton(
                                text = if (vm.updateUi.checking) "Checking\u2026" else "Check",
                                onClick = { vm.manualCheckUpdates() },
                                enabled = !vm.updateUi.checking,
                            )
                        },
                    )
                    HorizontalDivider(color = CinemaColors.Hair, modifier = Modifier.padding(horizontal = 14.dp))
                    SettingRow(
                        icon = Icons.Rounded.Refresh,
                        title = "Check on launch",
                        subtitle = "Looks for a new version when the app opens. No personal data is sent.",
                        trailing = {
                            ToggleSwitch(
                                checked = settings.checkUpdates,
                                onCheckedChange = { checked -> vm.updateSettings { it.copy(checkUpdates = checked) } },
                            )
                        },
                    )
                }
                Spacer(Modifier.height(12.dp))
                GlassGroup {
                    Column(Modifier.padding(16.dp)) {
                        Text("MyCinema Mobile", color = CinemaColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Version ${BuildConfig.VERSION_NAME}",
                            color = CinemaColors.Muted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        Text(
                            "Your videos are read and played on this device. Nothing is uploaded.",
                            color = CinemaColors.InkDim,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun FolderChip(folder: FolderInfo, onRemove: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.055f))
            .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = CinemaColors.InkDim, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = folder.name,
            color = CinemaColors.InkDim,
            fontSize = 12.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconBtn(
            icon = Icons.Rounded.Close,
            contentDescription = "Remove folder",
            onClick = onRemove,
            modifier = Modifier.size(32.dp),
        )
    }
}

@Composable
private fun UpdateSheet(vm: CinemaViewModel, release: UpdateRelease, onDismiss: () -> Unit) {
    val ui = vm.updateUi
    val shape = RoundedCornerShape(14.dp)
    CinemaSheet(onDismiss = onDismiss) {
        SheetHeader("Update available", onClose = onDismiss, closeEnabled = !ui.installing)
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.08f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, tint = CinemaColors.InkDim, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "MyCinema ${release.version}",
                        color = CinemaColors.Ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val meta = buildList {
                        if (release.size > 0) add(formatMegabytes(release.size))
                        if (release.publishedAt.isNotBlank()) add(release.publishedAt.take(10))
                    }.joinToString(" \u00B7 ")
                    Text(
                        text = meta.ifBlank { "Version ${release.version}" },
                        color = CinemaColors.Muted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            val notes = cleanReleaseNotes(release.notes)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 210.dp)
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(1.dp, CinemaColors.Hair, shape)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
            ) {
                Text(
                    text = notes.ifBlank { "A newer version of MyCinema is ready." },
                    color = CinemaColors.InkDim,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            }
            if (ui.installing || ui.progress != null) {
                Spacer(Modifier.height(14.dp))
                val progress = ui.progress ?: 0
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                    color = CinemaColors.Accent,
                    trackColor = Color.White.copy(alpha = 0.1f),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (progress >= 100) "Opening the installer\u2026" else "Downloading\u2026 $progress%",
                    color = CinemaColors.Muted,
                    fontSize = 12.sp,
                )
            }
            if (ui.note.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = ui.note,
                    color = if (ui.note.contains("Allow", ignoreCase = true)) CinemaColors.Ink else CinemaColors.InkDim,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(
                    text = "Later",
                    onClick = onDismiss,
                    enabled = !ui.installing,
                    modifier = Modifier.weight(1f).height(46.dp),
                )
                PillButton(
                    text = if (ui.installing) "Downloading\u2026" else "Install update",
                    onClick = { vm.installUpdate() },
                    primary = true,
                    enabled = !ui.installing,
                    icon = Icons.Rounded.Download,
                    modifier = Modifier.weight(1f).height(46.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
