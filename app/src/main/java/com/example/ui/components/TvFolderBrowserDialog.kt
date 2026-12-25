package com.example.ui.components

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.SaveLocationManager
import java.io.File

/**
 * D-pad navigable fallback folder browser used on Android TV devices where the OS
 * does not ship a working SAF ACTION_OPEN_DOCUMENT_TREE picker (or ships a stub).
 * Uses only real OS-provided zero-permission directories from Context.getExternalFilesDirs().
 */
@Composable
fun TvFolderBrowserDialog(
    fallbackReason: String?,
    onSelectFolder: (Uri, String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val roots = remember(context) { SaveLocationManager.getAccessibleStorageRoots(context) }

    var selectedRoot by remember(roots) {
        mutableStateOf(if (roots.size == 1) roots.first() else null)
    }
    var currentDir by remember(roots) {
        mutableStateOf(if (roots.size == 1) roots.first().directory else null)
    }
    var refreshTick by remember { mutableIntStateOf(0) }
    var showCreateFolderInput by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var inlineError by remember { mutableStateOf<String?>(null) }

    val primaryFocusRequester = remember { FocusRequester() }

    val childFolders = remember(currentDir, refreshTick) {
        currentDir?.let { SaveLocationManager.listChildFolders(it) }.orEmpty()
    }

    val isAtRootOfVolume = remember(selectedRoot, currentDir) {
        val r = selectedRoot?.directory?.let { runCatching { it.canonicalPath }.getOrNull() }
        val c = currentDir?.let { runCatching { it.canonicalPath }.getOrNull() }
        r != null && c != null && r == c
    }

    LaunchedEffect(selectedRoot, currentDir) {
        runCatching { primaryFocusRequester.requestFocus() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("tv_folder_browser_dialog"),
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Select Save Folder",
                    style = MaterialTheme.typography.titleLarge
                )
                val activeRoot = selectedRoot
                val activeDir = currentDir
                val pathSubtitle = if (activeRoot != null && activeDir != null) {
                    SaveLocationManager.formatAccessibleFolderLabel(activeRoot, activeDir)
                } else {
                    "Choose a storage volume"
                }
                Text(
                    text = pathSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!fallbackReason.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = fallbackReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }

                if (!inlineError.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = inlineError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }

                if (roots.isEmpty()) {
                    Text(
                        text = "No writable storage folders are currently available on this device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (selectedRoot == null || currentDir == null) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(roots, key = { _, root -> root.directory.absolutePath }) { index, root ->
                            JaasFocusableCard(
                                onClick = {
                                    inlineError = null
                                    selectedRoot = root
                                    currentDir = root.directory
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (index == 0) Modifier.focusRequester(primaryFocusRequester) else Modifier)
                                    .testTag("tv_storage_root_$index")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(
                                        imageVector = if (root.isRemovable) Icons.Default.Usb else Icons.Default.SdStorage,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = root.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = if (root.isRemovable) "External / USB volume" else "Internal device storage",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Navigation controls: Up / Storage Volumes + New Folder
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!isAtRootOfVolume || roots.size > 1) {
                            TvFocusableOutlinedActionButton(
                                text = if (isAtRootOfVolume) "Volumes" else "Up",
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                onClick = {
                                    inlineError = null
                                    showCreateFolderInput = false
                                    if (isAtRootOfVolume) {
                                        selectedRoot = null
                                        currentDir = null
                                    } else {
                                        currentDir = currentDir?.parentFile ?: selectedRoot?.directory
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tv_folder_up_button")
                            )
                        }
                        TvFocusableOutlinedActionButton(
                            text = "New Folder",
                            icon = Icons.Default.CreateNewFolder,
                            onClick = {
                                inlineError = null
                                showCreateFolderInput = !showCreateFolderInput
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tv_folder_new_button")
                        )
                    }

                    if (showCreateFolderInput) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = newFolderName,
                                onValueChange = { newFolderName = it.take(40) },
                                label = { Text("Folder name") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tv_folder_new_name_input")
                            )
                            Button(
                                onClick = {
                                    val parent = currentDir
                                    if (parent != null && newFolderName.isNotBlank()) {
                                        val created = SaveLocationManager.createSubfolderInAccessibleDir(
                                            context = context,
                                            parentDir = parent,
                                            rawName = newFolderName
                                        )
                                        if (created != null) {
                                            currentDir = created
                                            newFolderName = ""
                                            showCreateFolderInput = false
                                            inlineError = null
                                            refreshTick++
                                        } else {
                                            inlineError = "Could not create folder here. Try another name."
                                        }
                                    }
                                },
                                enabled = newFolderName.isNotBlank(),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("tv_folder_create_confirm_button")
                            ) {
                                Text("Create")
                            }
                        }
                    }

                    if (childFolders.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = "No subfolders here. Press \"Select This Folder\" to save received files in this location.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(childFolders, key = { _, folder -> folder.absolutePath }) { index, folder ->
                                FolderRowItem(
                                    folder = folder,
                                    onClick = {
                                        inlineError = null
                                        currentDir = folder
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (index == 0) Modifier.focusRequester(primaryFocusRequester) else Modifier)
                                        .testTag("tv_folder_item_$index")
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val activeRoot = selectedRoot
            val activeDir = currentDir
            if (activeRoot != null && activeDir != null) {
                var isFocused by remember { mutableStateOf(false) }
                Button(
                    onClick = {
                        val label = SaveLocationManager.formatAccessibleFolderLabel(activeRoot, activeDir)
                        onSelectFolder(Uri.fromFile(activeDir), label)
                    },
                    border = if (isFocused) BorderStroke(2.5.dp, MaterialTheme.colorScheme.onPrimary) else null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .onFocusChanged { isFocused = it.isFocused }
                        .then(if (childFolders.isEmpty()) Modifier.focusRequester(primaryFocusRequester) else Modifier)
                        .testTag("tv_folder_select_current_button")
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Select This Folder")
                }
            }
        },
        dismissButton = {
            var isFocused by remember { mutableStateOf(false) }
            OutlinedButton(
                onClick = onDismiss,
                border = BorderStroke(
                    width = if (isFocused) 2.5.dp else 1.dp,
                    color = if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .onFocusChanged { isFocused = it.isFocused }
                    .testTag("tv_folder_cancel_button")
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun FolderRowItem(
    folder: File,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    JaasFocusableCard(
        onClick = onClick,
        cornerRadius = 14.dp,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = folder.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TvFocusableOutlinedActionButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(
            width = if (isFocused) 2.5.dp else 1.dp,
            color = if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .onFocusChanged { isFocused = it.isFocused }
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
