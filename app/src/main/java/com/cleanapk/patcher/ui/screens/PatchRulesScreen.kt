package com.cleanapk.patcher.ui.screens

import android.graphics.drawable.Drawable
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cleanapk.patcher.PatchRules
import com.cleanapk.patcher.ui.components.TargetAppHeaderCard

@Composable
fun PatchRulesScreen(
    appName: String,
    packageName: String?,
    versionName: String?,
    totalSizeBytes: Long,
    splitCount: Int,
    icon: Drawable?,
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
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TargetAppHeaderCard(
            appName = appName,
            packageName = packageName,
            versionName = versionName,
            totalSizeBytes = totalSizeBytes,
            splitCount = splitCount,
            icon = icon
        )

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
            title = "Other Ad Networks",
            subtitle = "AppLovin, IronSource, Pangle (ByteDance), and Vungle",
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
            title = "Allow Screenshots (Bypass FLAG_SECURE)",
            subtitle = "NOPs Window.setFlags / addFlags(FLAG_SECURE) calls",
            checked = rules.bypassFlagSecure,
            onCheckedChange = { checked -> onRulesChange { it.copy(bypassFlagSecure = checked) } }
        )

        RuleToggleCard(
            title = "Strip Ad & Tracker Manifest Services",
            subtitle = "Neutralizes AdActivity, FirebaseInitProvider & ad services in AndroidManifest.xml",
            checked = rules.stripManifestServices,
            onCheckedChange = { checked -> onRulesChange { it.copy(stripManifestServices = checked) } }
        )

        OutlinedTextField(
            value = rules.customPrefixesCsv,
            onValueChange = { text -> onRulesChange { it.copy(customPrefixesCsv = text) } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Custom Package Prefix Filter (optional)") },
            placeholder = { Text("e.g. com.custom.ads., com.tracker.") },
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
