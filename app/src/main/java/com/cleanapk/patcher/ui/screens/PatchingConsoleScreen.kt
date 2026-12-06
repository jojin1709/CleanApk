package com.cleanapk.patcher.ui.screens

import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import android.content.pm.PackageInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cleanapk.patcher.ui.components.TargetAppHeaderCard

@Composable
fun PatchingConsoleScreen(
    appName: String,
    packageName: String?,
    versionName: String?,
    totalSizeBytes: Long,
    splitCount: Int,
    packageInfo: PackageInfo?,
    logs: List<String>,
    patchedMethods: List<String>,
    isPatching: Boolean,
    patchCompleted: Boolean,
    isWaitingForUninstall: Boolean,
    isInstalling: Boolean,
    installSuccess: Boolean,
    signatureConflictPackage: String?,
    installError: String?,
    exportMessage: String?,
    onInstallClick: () -> Unit,
    onExportClick: () -> Unit,
    onUninstallOriginalClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var showMethodsDetails by remember { mutableStateOf(false) }

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) {
            listState.animateScrollToItem(logs.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isPatching || isInstalling || isWaitingForUninstall) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        TargetAppHeaderCard(
            appName = appName,
            packageName = packageName,
            versionName = versionName,
            totalSizeBytes = totalSizeBytes,
            splitCount = splitCount,
            packageInfo = packageInfo
        )

        if (isPatching) {
            val progressPercent = remember(logs.size) {
                when {
                    logs.any { it.startsWith("[SIGN]") } -> 0.85f
                    logs.any { it.startsWith("[RUST]") } -> 0.55f
                    logs.any { it.startsWith("[EXTRACT]") } -> 0.25f
                    else -> 0.10f
                }
            }
            val statusText = logs.lastOrNull() ?: "Loading patches..."
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(150.dp)) {
                        CircularProgressIndicator(
                            progress = { progressPercent },
                            modifier = Modifier.fillMaxSize(),
                            strokeWidth = 8.dp,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                        Text(
                            text = "${(progressPercent * 100).toInt()}%",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 2
                    )
                }
            }
        }

        // Color-coded monospace terminal log
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF101317))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(logs) { line ->
                val textColor = when {
                    line.startsWith("[ERROR]") || line.startsWith("[CONFLICT]") -> Color(0xFFFF6B6B)
                    line.startsWith("[RUST]") -> Color(0xFFFFB74D)
                    line.startsWith("[MANIFEST]") -> Color(0xFF38BDF8)
                    line.startsWith("[SIGN]") || line.startsWith("[DONE]") -> Color(0xFF34D399)
                    line.startsWith("[WARN]") -> Color(0xFFFFD166)
                    else -> Color(0xFFE0E2E6)
                }
                Text(
                    text = line,
                    color = textColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }

        // Expandable Patched Methods Details Card
        if (patchedMethods.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showMethodsDetails = !showMethodsDetails },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Patched Methods Details (${patchedMethods.size})",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (showMethodsDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle details"
                        )
                    }
                    AnimatedVisibility(visible = showMethodsDetails) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .heightIn(max = 140.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(patchedMethods) { methodSig ->
                                Text(
                                    text = "• $methodSig",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        if (exportMessage != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = exportMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (installSuccess) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Patched APK installed successfully!",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else if (signatureConflictPackage != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Signature Conflict Detected",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Uninstall the original Play Store-signed app ($signatureConflictPackage) first, then tap Retry Install.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onUninstallOriginalClick(signatureConflictPackage) }) {
                            Text("Uninstall Original")
                        }
                        Button(onClick = onInstallClick) {
                            Text("Retry Install")
                        }
                    }
                }
            }
        } else if (installError != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Error: $installError",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        if (isWaitingForUninstall) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Waiting for uninstall confirmation... Install prompt will open automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        if (patchCompleted && !installSuccess) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onExportClick,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export to Downloads")
                    }
                    if (packageName != null && signatureConflictPackage == null) {
                        OutlinedButton(
                            onClick = { onUninstallOriginalClick(packageName) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Uninstall Only")
                        }
                    }
                }
                Button(
                    onClick = onInstallClick,
                    enabled = !isInstalling && !isWaitingForUninstall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(
                        when {
                            isWaitingForUninstall -> "Waiting for Uninstall..."
                            isInstalling -> "Installing..."
                            packageName != null -> "Uninstall Original & Install Patched"
                            else -> "Install Patched App"
                        }
                    )
                }
            }
        }
    }
}
