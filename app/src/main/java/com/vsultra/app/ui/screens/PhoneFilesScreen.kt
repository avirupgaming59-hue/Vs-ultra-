package com.vsultra.app.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vsultra.app.R
import com.vsultra.app.domain.WorkspaceFile
import com.vsultra.app.domain.WorkspaceSearchMatch
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import com.vsultra.app.ui.theme.LocalVsExtraColors
import com.vsultra.app.viewmodel.VsUltraViewModel

@Composable
fun PhoneFilesScreen(
    viewModel: VsUltraViewModel,
    workspaceSlug: String,
    files: List<WorkspaceFile>,
    searchResults: List<WorkspaceSearchMatch>,
) {
    val context = LocalContext.current
    val extra = LocalVsExtraColors.current

    var showNewFileDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var viewingFile by remember { mutableStateOf<WorkspaceFile?>(null) }
    var editedContent by remember { mutableStateOf("") }
    var renamingFile by remember { mutableStateOf<WorkspaceFile?>(null) }
    var renameTargetPath by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var deletingFile by remember { mutableStateOf<WorkspaceFile?>(null) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri != null) {
            val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes != null) {
                val mime = context.contentResolver.getType(uri).orEmpty()
                val ext = when {
                    mime.contains("png") -> "png"
                    mime.contains("webp") -> "webp"
                    mime.contains("gif") -> "gif"
                    else -> "jpg"
                }
                val targetName = "assets/media_${System.currentTimeMillis()}.$ext"
                viewModel.saveUserBinaryFile(targetName, bytes)
                viewModel.pushNotification("success", "Media Imported", "Saved $targetName (${bytes.size} bytes)")
            }
        }
    }

    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val displayName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()?.replace(Regex("[^a-zA-Z0-9._-]"), "_")?.takeIf { it.isNotBlank() }
                ?: "imported_${System.currentTimeMillis()}.bin"
            val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes != null) {
                viewModel.saveUserBinaryFile(displayName, bytes)
                viewModel.pushNotification("success", "File Imported", "Saved $displayName (${bytes.size} bytes)")
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Workspace Files ($workspaceSlug)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Authoritative storage at filesDir/workspaces/$workspaceSlug. Supports create, edit, save, rename/move & full-text search.",
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.textMuted,
                    )
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { q ->
                            searchQuery = q
                            viewModel.searchFiles(q)
                        },
                        label = { Text(stringResource(R.string.label_search_workspace)) },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        searchQuery = ""
                                        viewModel.searchFiles("")
                                    },
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("workspace_search_input"),
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showNewFileDialog = true }, modifier = Modifier.weight(1f).testTag("new_file_button")) {
                            Icon(Icons.AutoMirrored.Rounded.NoteAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("File")
                        }
                        OutlinedButton(onClick = { showNewFolderDialog = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Folder")
                        }
                        OutlinedButton(onClick = { viewModel.syncBidirectional() }, modifier = Modifier.weight(1f).testTag("sync_files_button")) {
                            Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Sync")
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { documentPicker.launch(arrayOf("text/*", "application/json", "*/*")) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import Doc")
                        }
                        OutlinedButton(
                            onClick = {
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Photo Picker")
                        }
                    }
                }
            }
        }

        if (searchQuery.isNotBlank()) {
            item {
                Text(
                    "Search Matches (${searchResults.size})",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                )
            }
            if (searchResults.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Text(
                            "No matches found for \"$searchQuery\" in $workspaceSlug.",
                            style = MaterialTheme.typography.bodySmall,
                            color = extra.textMuted,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else {
                items(searchResults, key = { "${it.relativePath}:${it.lineNumber}:${it.matchType}" }) { hit ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 720.dp)
                            .clickable {
                                val matchedFile = files.firstOrNull { it.relativePath == hit.relativePath && !it.isDirectory }
                                if (matchedFile != null) {
                                    viewingFile = matchedFile
                                    editedContent = matchedFile.previewContent
                                }
                            }
                            .testTag("search_hit_${hit.relativePath}"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${hit.relativePath}${if (hit.lineNumber > 0) " : line ${hit.lineNumber}" else " (${hit.matchType})"}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (hit.snippet.isNotBlank()) {
                                Text(
                                    hit.snippet,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = extra.textMuted,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            items(files, key = { it.relativePath }) { file ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 720.dp)
                        .clickable(enabled = !file.isDirectory) {
                            viewingFile = file
                            editedContent = file.previewContent
                        },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (file.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description,
                            contentDescription = null,
                            tint = if (file.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(file.relativePath, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (file.isDirectory) "Directory" else "${file.language} • ${file.sizeBytes} bytes",
                                style = MaterialTheme.typography.labelSmall,
                                color = extra.textMuted,
                            )
                        }
                        IconButton(
                            onClick = {
                                renamingFile = file
                                renameTargetPath = file.relativePath
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("rename_file_${file.relativePath}"),
                        ) {
                            Icon(
                                Icons.Rounded.DriveFileRenameOutline,
                                contentDescription = "Rename ${file.name}",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(
                            onClick = { deletingFile = file },
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete ${file.name}", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    if (showNewFileDialog) {
        var name by remember { mutableStateOf("app.ts") }
        var body by remember { mutableStateOf("export const ready = true;\n") }
        AlertDialog(
            onDismissRequest = { showNewFileDialog = false },
            title = { Text("Create Workspace File") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Relative Path") }, singleLine = true)
                    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Initial Content") }, minLines = 3)
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (name.isNotBlank()) viewModel.saveUserFile(name, body)
                    showNewFileDialog = false
                }) { Text("Create") }
            },
            dismissButton = { OutlinedButton(onClick = { showNewFileDialog = false }) { Text("Cancel") } },
        )
    }

    if (showNewFolderDialog) {
        var folder by remember { mutableStateOf("src/components") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("Create Folder") },
            text = {
                OutlinedTextField(value = folder, onValueChange = { folder = it }, label = { Text("Folder Path") }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    if (folder.isNotBlank()) viewModel.createUserFolder(folder)
                    showNewFolderDialog = false
                }) { Text("Create") }
            },
            dismissButton = { OutlinedButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") } },
        )
    }

    renamingFile?.let { file ->
        AlertDialog(
            onDismissRequest = { renamingFile = null },
            title = { Text(stringResource(R.string.action_rename_file)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("From: ${file.relativePath}", style = MaterialTheme.typography.labelSmall, color = extra.textMuted)
                    OutlinedTextField(
                        value = renameTargetPath,
                        onValueChange = { renameTargetPath = it },
                        label = { Text("New Relative Path") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("rename_target_input"),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameTargetPath.isNotBlank() && renameTargetPath != file.relativePath) {
                            viewModel.renameUserFile(file.relativePath, renameTargetPath.trim())
                            if (searchQuery.isNotBlank()) viewModel.searchFiles(searchQuery)
                        }
                        renamingFile = null
                    },
                    modifier = Modifier.testTag("confirm_rename_button"),
                ) { Text("Rename") }
            },
            dismissButton = { OutlinedButton(onClick = { renamingFile = null }) { Text("Cancel") } },
        )
    }

    deletingFile?.let { file ->
        AlertDialog(
            onDismissRequest = { deletingFile = null },
            title = { Text("Delete ${file.name}?") },
            text = { Text("Permanently delete '${file.relativePath}' from $workspaceSlug?") },
            confirmButton = {
                Button(onClick = {
                    viewModel.deleteUserFile(file.relativePath)
                    deletingFile = null
                }) { Text("Delete") }
            },
            dismissButton = { OutlinedButton(onClick = { deletingFile = null }) { Text("Cancel") } },
        )
    }

    viewingFile?.let { file ->
        AlertDialog(
            onDismissRequest = { viewingFile = null },
            title = { Text(file.relativePath, style = MaterialTheme.typography.titleMedium) },
            text = {
                OutlinedTextField(
                    value = editedContent,
                    onValueChange = { editedContent = it },
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFamily),
                    minLines = 8,
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth().height(260.dp),
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.saveUserFile(file.relativePath, editedContent)
                    if (searchQuery.isNotBlank()) viewModel.searchFiles(searchQuery)
                    viewingFile = null
                }) { Text("Save") }
            },
            dismissButton = { OutlinedButton(onClick = { viewingFile = null }) { Text("Close") } },
        )
    }
}
