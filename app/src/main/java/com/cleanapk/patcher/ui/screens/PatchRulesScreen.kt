package com.cleanapk.patcher.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.cleanapk.patcher.DetectedPackage
import com.cleanapk.patcher.PatchRules
import com.cleanapk.patcher.ui.components.TargetAppHeaderCard

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PatchRulesScreen(
    appName: String,
    packageName: String?,
    versionName: String?,
    totalSizeBytes: Long,
    splitCount: Int,
    iconBitmap: ImageBitmap?,
    rules: PatchRules,
    detectedPackages: List<DetectedPackage>,
    isScanningPackages: Boolean,
    onRulesChange: ((PatchRules) -> PatchRules) -> Unit,
    onAddCustomPackage: (String) -> Unit,
    onStartPatching: () -> Unit,
    modifier: Modifier = Modifier
) {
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
            iconBitmap = iconBitmap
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
