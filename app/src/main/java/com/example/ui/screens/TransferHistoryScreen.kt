package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FormatUtils
import com.example.data.TransferHistoryEntity
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.ui.components.JaasTopBar
import com.example.ui.components.fileTypeIcon
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class FileTypeFilter(val label: String) {
    ALL("All Types"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    MUSIC("Music"),
    DOCUMENTS("Documents"),
    APKS("APKs")
}

@Composable
fun TransferHistoryScreen(
    history: List<TransferHistoryEntity>,
    onOpenFile: (String?, String, String) -> Unit,
    onShareFile: (String, String, String) -> Unit,
    onDeleteItem: (Long) -> Unit,
    onDeleteFileAndItem: (TransferHistoryEntity) -> Unit,
    onClearHistory: () -> Unit,
    onNavigateBack: () -> Unit
) {
    var directionFilter by remember { mutableStateOf("ALL") }
    var fileTypeFilter by remember { mutableStateOf(FileTypeFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var pendingDeleteFile by remember { mutableStateOf<TransferHistoryEntity?>(null) }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    val filtered = remember(history, directionFilter, fileTypeFilter, searchQuery) {
        val query = searchQuery.trim().lowercase()
        history.filter { entry ->
            val matchesDirection = when (directionFilter) {
                "SENT" -> entry.direction == TransferDirection.SENT.name
                "RECEIVED" -> entry.direction == TransferDirection.RECEIVED.name
                else -> true
            }
            val matchesType = matchesFileType(entry, fileTypeFilter)
            val matchesSearch = query.isEmpty() ||
                entry.fileName.lowercase().contains(query) ||
                entry.peerName.lowercase().contains(query)
            matchesDirection && matchesType && matchesSearch
        }
    }

    val groupedByDate = remember(filtered) {
        filtered.groupBy { formatDateGroupHeader(it.timestampMillis) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Transfer History",
                subtitle = "${history.size} transfer(s)",
                onNavigateBack = onNavigateBack,
                actions = {
                    if (history.isNotEmpty()) {
                        IconButton(
                            onClick = { showClearAllConfirm = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("history_clear_all_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = "Clear transfer history",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Search Bar
                item {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search files or devices") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("history_search_input")
                    )
                }

                // Direction Filters (All / Received / Sent)
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = directionFilter == "ALL",
                            onClick = { directionFilter = "ALL" },
                            label = { Text("All") },
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("history_filter_all")
                        )
                        FilterChip(
                            selected = directionFilter == "RECEIVED",
                            onClick = { directionFilter = "RECEIVED" },
                            label = { Text("Received") },
                            leadingIcon = {
                                Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("history_filter_received")
                        )
                        FilterChip(
                            selected = directionFilter == "SENT",
                            onClick = { directionFilter = "SENT" },
                            label = { Text("Sent") },
                            leadingIcon = {
                                Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("history_filter_sent")
                        )
                    }
                }

                // File Type Filter Chips
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(FileTypeFilter.entries) { filter ->
                            FilterChip(
                                selected = fileTypeFilter == filter,
                                onClick = { fileTypeFilter = filter },
                                label = { Text(filter.label) },
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .testTag("history_type_${filter.name.lowercase()}")
                            )
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(40.dp)
                                )
                                Text(
                                    text = if (history.isEmpty()) "No Transfers Yet" else "No Matching Transfers",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (history.isEmpty()) {
                                        "Files you send or receive will appear in this timeline."
                                    } else {
                                        "Try adjusting your search or filter selection."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    groupedByDate.forEach { (dateLabel, entries) ->
                        item(key = "header_$dateLabel") {
                            Text(
                                text = dateLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                            )
                        }

                        item(key = "group_$dateLabel") {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    entries.forEachIndexed { idx, entry ->
                                        if (idx > 0) {
                                            HorizontalDivider(
                                                color = MaterialTheme.colorScheme.outlineVariant,
                                                modifier = Modifier.padding(horizontal = 16.dp)
                                            )
                                        }
                                        TimelineHistoryRow(
                                            entry = entry,
                                            onOpenFile = onOpenFile,
                                            onShareFile = onShareFile,
                                            onDeleteHistory = { onDeleteItem(entry.id) },
                                            onRequestDeleteFile = { pendingDeleteFile = entry }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }

    pendingDeleteFile?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDeleteFile = null },
            title = { Text("Delete Received File?") },
            text = {
                Text("This will delete \"${entry.fileName}\" from your device and remove it from transfer history.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteFile = null
                        onDeleteFileAndItem(entry)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete File")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingDeleteFile = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text("Clear Transfer History?") },
            text = {
                Text("This removes the timeline records only. Your saved files will remain on your device.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearAllConfirm = false
                        onClearHistory()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Clear History")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showClearAllConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun TimelineHistoryRow(
    entry: TransferHistoryEntity,
    onOpenFile: (String?, String, String) -> Unit,
    onShareFile: (String, String, String) -> Unit,
    onDeleteHistory: () -> Unit,
    onRequestDeleteFile: () -> Unit
) {
    val isReceived = entry.direction == TransferDirection.RECEIVED.name
    val isSuccess = entry.status == TransferStatus.COMPLETED.name
    val canAccessFile = isSuccess && !entry.savedUri.isNullOrBlank()
    val timeOnly = remember(entry.timestampMillis) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(entry.timestampMillis))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = canAccessFile) {
                onOpenFile(entry.savedUri, entry.mimeType, entry.fileName)
            }
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("history_item_${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        if (isReceived) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.primaryContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = fileTypeIcon(entry.mimeType, entry.fileName),
                    contentDescription = null,
                    tint = if (isReceived) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildString {
                    append(if (isReceived) "From " else "To ")
                    append(entry.peerName)
                    append(" • ")
                    append(FormatUtils.formatBytes(entry.fileSizeBytes))
                    if (isSuccess && entry.activeDurationMillis > 0L) {
                        append(" • ")
                        append(FormatUtils.formatDuration(entry.activeDurationMillis))
                    }
                    if (isSuccess && entry.averageSpeedBps > 0L) {
                        append(" • ")
                        append(FormatUtils.formatSpeed(entry.averageSpeedBps))
                    }
                    append(" • ")
                    append(timeOnly)
                    if (!isSuccess) {
                        append(" • ")
                        append(entry.status.lowercase().replaceFirstChar { it.uppercase() })
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isSuccess) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onDeleteHistory,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Remove from history",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (canAccessFile && entry.savedUri != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { onOpenFile(entry.savedUri, entry.mimeType, entry.fileName) },
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (entry.mimeType.startsWith("video/") || entry.mimeType.startsWith("audio/")) "Play" else "Open")
                }
                TextButton(
                    onClick = { onShareFile(entry.savedUri, entry.mimeType, entry.fileName) },
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Share")
                }
                if (isReceived) {
                    TextButton(
                        onClick = onRequestDeleteFile,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Delete File")
                    }
                }
            }
        }
    }
}

private fun matchesFileType(entry: TransferHistoryEntity, filter: FileTypeFilter): Boolean {
    val mime = entry.mimeType.lowercase()
    val name = entry.fileName.lowercase()
    return when (filter) {
        FileTypeFilter.ALL -> true
        FileTypeFilter.PHOTOS -> mime.startsWith("image/")
        FileTypeFilter.VIDEOS -> mime.startsWith("video/")
        FileTypeFilter.MUSIC -> mime.startsWith("audio/")
        FileTypeFilter.APKS -> mime.contains("android.package-archive") || name.endsWith(".apk")
        FileTypeFilter.DOCUMENTS -> mime.contains("pdf") || mime.startsWith("text/") ||
            mime.contains("word") || mime.contains("document") ||
            name.endsWith(".pdf") || name.endsWith(".doc") || name.endsWith(".docx") || name.endsWith(".txt")
    }
}

private fun formatDateGroupHeader(timestampMillis: Long): String {
    val target = Calendar.getInstance().apply { timeInMillis = timestampMillis }
    val today = Calendar.getInstance()
    val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }

    return when {
        target.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            target.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) -> "Today"
        target.get(Calendar.YEAR) == yesterday.get(Calendar.YEAR) &&
            target.get(Calendar.DAY_OF_YEAR) == yesterday.get(Calendar.DAY_OF_YEAR) -> "Yesterday"
        else -> SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(timestampMillis))
    }
}
