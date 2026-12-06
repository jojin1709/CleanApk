package com.cleanapk.patcher.ui.screens

import android.content.pm.PackageInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cleanapk.patcher.DetectedPackage
import com.cleanapk.patcher.PatchRules
import com.cleanapk.patcher.pipeline.PatchSourceConfig
import com.cleanapk.patcher.ui.components.TargetAppHeaderCard

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PatchRulesScreen(
    appName: String,
    packageName: String?,
    versionName: String?,
    totalSizeBytes: Long,
    splitCount: Int,
    packageInfo: PackageInfo?,
    rules: PatchRules,
    detectedPackages: List<DetectedPackage>,
    isScanningPackages: Boolean,
    patchSources: List<PatchSourceConfig>,
    isSyncingSource: Boolean,
    sourceSyncError: String?,
    installedGmsCorePackage: String?,
    onRulesChange: ((PatchRules) -> PatchRules) -> Unit,
    onAddCustomPackage: (String) -> Unit,
    onAddPatchSource: (String) -> Unit,
    onTogglePatchSource: (String) -> Unit,
    onDeletePatchSource: (String) -> Unit,
    onStartPatching: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var sourceUrlInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TargetAppHeaderCard(
            appName = appName,
            packageName = packageName,
            versionName = versionName,
            totalSizeBytes = totalSizeBytes,
            splitCount = splitCount,
            packageInfo = packageInfo
        )

        RuleToggleCard(
            title = "Block Google AdMob",
            subtitle = "Stubs gms/ads, gms/internal/ads & com/google/ads",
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
            title = "Major & Regional Ad Networks",
            subtitle = "AppLovin, IronSource, Pangle, Vungle, Mintegral, Tencent (qq.e), Kuaishou, InMobi, Chartboost, Smaato, Tapjoy, Yandex",
            checked = rules.blockOtherAds,
            onCheckedChange = { checked -> onRulesChange { it.copy(blockOtherAds = checked) } }
        )

        RuleToggleCard(
            title = "Attribution & Analytics",
            subtitle = "AppsFlyer, Mixpanel, and Adjust SDKs",
            checked = rules.blockAttribution,
            onCheckedChange = { checked -> onRulesChange { it.copy(blockAttribution = checked) } }
        )

        RuleToggleCard(
            title = "Disable Firebase Analytics & Crashlytics",
            subtitle = "Stubs logEvent, recordException & collection toggles",
            checked = rules.disableFirebase,
            onCheckedChange = { checked -> onRulesChange { it.copy(disableFirebase = checked) } }
        )

        RuleToggleCard(
            title = "Block Obfuscated Ad Endpoints (String Fingerprints)",
            subtitle = "Aggressive (May crash apps with tamper checks). Stubs methods referencing exact ad domains (doubleclick, googlesyndication, ca-app-pub-).",
            checked = rules.blockObfuscatedStrings,
            onCheckedChange = { checked -> onRulesChange { it.copy(blockObfuscatedStrings = checked) } }
        )

        RuleToggleCard(
            title = "Allow Screenshots (Bypass FLAG_SECURE)",
            subtitle = "NOPs Window.setFlags / addFlags(FLAG_SECURE) calls",
            checked = rules.bypassFlagSecure,
            onCheckedChange = { checked -> onRulesChange { it.copy(bypassFlagSecure = checked) } }
        )

        RuleToggleCard(
            title = "Strip Ad & Tracker Manifest Activities",
            subtitle = "Aggressive (May crash apps with tamper checks). Neutralizes standalone AdActivity declarations in AndroidManifest.xml.",
            checked = rules.stripManifestServices,
            onCheckedChange = { checked -> onRulesChange { it.copy(stripManifestServices = checked) } }
        )

        // MicroG (GmsCore) Support Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "MicroG (GmsCore) Support",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Fix Google Login on patched apps by redirecting GMS authorities & preserving gms/auth.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = rules.enableMicrog,
                        onCheckedChange = { checked -> onRulesChange { it.copy(enableMicrog = checked) } }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (installedGmsCorePackage != null) {
                        "✓ GmsCore detected: $installedGmsCorePackage"
                    } else {
                        "GmsCore not detected (install ReVanced/Morphe MicroG for Google login)"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (installedGmsCorePackage != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    }
                )
                if (rules.enableMicrog) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Rename package (.clean) for side-by-side install",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = rules.renamePackageForMicrog,
                            onCheckedChange = { checked ->
                                onRulesChange { it.copy(renamePackageForMicrog = checked) }
                            }
                        )
                    }
                }
            }
        }

        // Detected Packages in App (DEX Inspector)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Detected Packages in App",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )
                    if (isScanningPackages) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Tap any package chip to add it to the custom filter below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (detectedPackages.isEmpty() && !isScanningPackages) {
                    Text(
                        text = "No third-party packages detected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        detectedPackages.take(18).forEach { pkg ->
                            FilterChip(
                                selected = pkg.suspectedAd,
                                onClick = { onAddCustomPackage(pkg.packageName) },
                                label = {
                                    Text(
                                        text = "${pkg.packageName} (${pkg.classCount})",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = if (pkg.suspectedAd) {
                                    FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                } else {
                                    FilterChipDefaults.filterChipColors()
                                }
                            )
                        }
                    }
                }
            }
        }

        // Third-Party Patch Sources (URL / GitHub Link)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Third-Party Patch Sources",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Import external JSON rule bundles or GitHub repo links.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isSyncingSource) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
                if (sourceSyncError != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = sourceSyncError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                patchSources.forEach { src ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Switch(
                            checked = src.enabled,
                            onCheckedChange = { onTogglePatchSource(src.id) }
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${src.name} (${src.packages.size} rules)",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = src.url,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { onDeletePatchSource(src.id) }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Remove source",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showAddSourceDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.AddLink, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Third-Party Source Link")
                }
            }
        }

        OutlinedTextField(
            value = rules.customPrefixesCsv,
            onValueChange = { text -> onRulesChange { it.copy(customPrefixesCsv = text) } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Custom Package Prefix Filter (optional)") },
            placeholder = { Text("e.g. com.crrepa.band., com.qq.e.") },
            supportingText = {
                Text("Comma-separated package prefixes whose void/boolean methods will be stubbed.")
            },
            minLines = 2
        )

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = onStartPatching,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Text("Patch, Align & Sign APK")
        }
    }

    if (showAddSourceDialog) {
        AlertDialog(
            onDismissRequest = { showAddSourceDialog = false },
            title = { Text("Add Patch Source Link") },
            text = {
                Column {
                    Text(
                        text = "Enter a direct JSON rules URL or GitHub repository URL (e.g. https://github.com/user/cleanapk-rules).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = sourceUrlInput,
                        onValueChange = { sourceUrlInput = it },
                        placeholder = { Text("https://...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (sourceUrlInput.isNotBlank()) {
                            onAddPatchSource(sourceUrlInput.trim())
                            sourceUrlInput = ""
                            showAddSourceDialog = false
                        }
                    }
                ) {
                    Text("Add & Sync")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddSourceDialog = false }) {
                    Text("Cancel")
                }
            }
        )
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
