package com.cleanapk.patcher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PatchingConsoleScreen(
    logs: List<String>,
    isPatching: Boolean,
    patchCompleted: Boolean,
    isInstalling: Boolean,
    installSuccess: Boolean,
    targetPackageName: String?,
    signatureConflictPackage: String?,
    installError: String?,
    onInstallClick: () -> Unit,
    onUninstallOriginalClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) {
            listState.animateScrollToItem(logs.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isPatching || isInstalling) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        // Terminal log output
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF121417))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(logs) { line ->
                val textColor = when {
                    line.startsWith("[ERROR]") || line.startsWith("[CONFLICT]") -> Color(0xFFFF6B6B)
                    line.startsWith("[WARN]") -> Color(0xFFFFD166)
                    line.startsWith("[RUST]") -> Color(0xFF64DFDF)
                    line.startsWith("[DONE]") || line.contains("succeeded") -> Color(0xFF80ED99)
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

        // Status / Action Prompts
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
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else if (signatureConflictPackage != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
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
                    Spacer(modifier = Modifier.height(10.dp))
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
        } else if (installError != null && !patchCompleted) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Error: $installError",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }

        if (patchCompleted && !installSuccess) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (targetPackageName != null && signatureConflictPackage == null) {
                    OutlinedButton(
                        onClick = { onUninstallOriginalClick(targetPackageName) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Uninstall Original App First (Recommended)")
                    }
                }
                Button(
                    onClick = onInstallClick,
                    enabled = !isInstalling,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(if (isInstalling) "Installing..." else "Install Patched APK(s)")
                }
            }
        }
    }
}
