package com.kino.desktop.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kino.desktop.data.local.AppPaths
import com.kino.desktop.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun OnboardingScreen(
    preferencesRepository: UserPreferencesRepository,
    onPickFolder: () -> File?,
    onFinished: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(0) }
    var selectedFolders by remember { mutableStateOf(AppPaths.defaultLibraryFolders()) }

    val standardFolders = remember {
        val home = System.getProperty("user.home")
        listOf(
            File(home, "Videos").absolutePath to "Videos",
            File(home, "Downloads").absolutePath to "Downloads",
            File(home, "Desktop").absolutePath to "Desktop"
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(2) { idx ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(
                                    if (idx <= step) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                        )
                    }
                }

                AnimatedContent(targetState = step, label = "desktop_onboarding") { currentStep ->
                    if (currentStep == 0) {
                        Column(
                            modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text("Choose your folders", style = MaterialTheme.typography.displaySmall)
                            Text(
                                "Videos and Downloads are selected by default. New files are organized into Series and Movies automatically.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(4.dp))

                            standardFolders.forEach { (path, label) ->
                                val selected = path in selectedFolders
                                FolderSelectRow(
                                    label = label,
                                    path = path,
                                    selected = selected,
                                    onClick = {
                                        selectedFolders = if (selected) selectedFolders - path else selectedFolders + path
                                    }
                                )
                            }

                            val customFolders = selectedFolders.filter { p -> standardFolders.none { it.first == p } }
                            customFolders.forEach { path ->
                                FolderSelectRow(
                                    label = File(path).name.ifBlank { path },
                                    path = path,
                                    selected = true,
                                    onClick = { selectedFolders = selectedFolders - path }
                                )
                            }

                            OutlinedButton(
                                onClick = {
                                    val picked = onPickFolder()
                                    if (picked != null && picked.isDirectory) {
                                        selectedFolders = selectedFolders + picked.absolutePath
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Add another folder")
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(64.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
                                }
                            }
                            Text("You're all set", style = MaterialTheme.typography.displaySmall)
                            Text(
                                "Kino will scan ${selectedFolders.size} ${if (selectedFolders.size == 1) "folder" else "folders"} in the background, group episodes, and save your place automatically.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (step == 0) {
                    Button(
                        onClick = { step = 1 },
                        enabled = selectedFolders.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) { Text("Next") }
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(
                            onClick = { step = 0 },
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) { Text("Back") }
                        Button(
                            onClick = {
                                scope.launch {
                                    preferencesRepository.setLibraryFolders(selectedFolders)
                                    preferencesRepository.setOnboardingCompleted(true)
                                    onFinished()
                                }
                            },
                            modifier = Modifier.weight(1.6f).heightIn(min = 52.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Open library")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderSelectRow(label: String, path: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            )
            .border(
                width = 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                Icons.Rounded.Folder,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selected) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
    }
}
