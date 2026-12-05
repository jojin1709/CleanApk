package com.cleanapk.patcher.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cleanapk.patcher.PatchRules
import com.cleanapk.patcher.pipeline.InstalledAppInfo

@Composable
fun PatchRulesScreen(
    selectedApp: InstalledAppInfo?,
    externalApkLabel: String?,
    rules: PatchRules,
    onRulesChange: ((PatchRules) -> PatchRules) -> Unit,
    onStartPatching: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Target Application",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = selectedApp?.appName ?: externalApkLabel ?: "Unknown APK",
                    style = MaterialTheme.typography.titleLarge
                )
                if (selectedApp != null) {
                    Text(
                        text = "${selectedApp.packageName} • v${selectedApp.versionName} " +
                            "(${selectedApp.splitCount + 1} APK file${if (selectedApp.splitCount > 0) "s" else ""})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        RuleToggleCard(
            title = "Block Google AdMob",
            subtitle = "Stubs Lcom/google/android/gms/ads/ loadAd, initialize & ad checks",
            checked = rules.blockAdmob,
            onCheckedChange = { checked -> onRulesChange { it.copy(blockAdmob = checked) } }
        )

        RuleToggleCard(
            title = "Block Unity & Meta Ads",
            subtitle = "Stubs Lcom/unity3d/ads/ and Lcom/facebook/ads/ entrypoints",
            checked = rules.blockUnityMeta,
            onCheckedChange = { checked -> onRulesChange { it.copy(blockUnityMeta = checked) } }
        )

        RuleToggleCard(
            title = "Disable Firebase Analytics & Crashlytics",
            subtitle = "Stubs logEvent, recordException & collection toggles",
            checked = rules.disableFirebase,
            onCheckedChange = { checked -> onRulesChange { it.copy(disableFirebase = checked) } }
        )

        OutlinedTextField(
            value = rules.customPrefixesCsv,
            onValueChange = { text -> onRulesChange { it.copy(customPrefixesCsv = text) } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Custom Package Prefix Filter (optional)") },
            placeholder = { Text("e.g. com.applovin., com.ironsource.") },
            supportingText = {
                Text("Comma-separated package prefixes whose void/boolean methods will be stubbed.")
            },
            minLines = 2
        )

        Spacer(modifier = Modifier.height(8.dp))

        Button(
            onClick = onStartPatching,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Text("Patch, Align & Sign APK")
        }
    }
}

@Composable
private fun RuleToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}
