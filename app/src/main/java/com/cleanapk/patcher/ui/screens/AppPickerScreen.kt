package com.cleanapk.patcher.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.cleanapk.patcher.pipeline.InstalledAppInfo
import com.cleanapk.patcher.ui.components.formatFileSize

private val CARD_GRADIENTS = listOf(
    listOf(Color(0xFF7F1D3A), Color(0xFF0F4C5C)),
    listOf(Color(0xFF0B4F8A), Color(0xFF0F5E5E)),
    listOf(Color(0xFF9A3412), Color(0xFF115E59)),
    listOf(Color(0xFF14532D), Color(0xFF0F4C5C))
)

@Composable
fun AppPickerScreen(
    apps: List<InstalledAppInfo>,
    searchQuery: String,
    showSystemApps: Boolean,
    isLoading: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onToggleShowSystemApps: (Boolean) -> Unit,
    onSelectApp: (InstalledAppInfo) -> Unit,
    onPickExternalApk: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showSearchBar by remember { mutableStateOf(false) }

    val filteredApps = remember(apps, searchQuery) {
        if (searchQuery.isBlank()) {
            apps
        } else {
            val q = searchQuery.trim().lowercase()
            apps.filter {
                it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        // Morphe-inspired header with brand + 3 circular action buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = Color(0xFF10B981), fontWeight = FontWeight.Bold)) {
                        append("Clean")
                    }
                    withStyle(SpanStyle(color = Color(0xFFF1F5F9), fontWeight = FontWeight.SemiBold)) {
                        append("Apk")
                    }
                },
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f)
            )

            CircleHeaderButton(
                icon = Icons.Default.FilterList,
                contentDescription = if (showSystemApps) "Showing System Apps" else "User Apps Only",
                highlighted = showSystemApps,
                onClick = { onToggleShowSystemApps(!showSystemApps) }
            )
            Spacer(modifier = Modifier.width(8.dp))
            CircleHeaderButton(
                icon = Icons.Default.FolderOpen,
                contentDescription = "Select External APK",
                highlighted = false,
                onClick = onPickExternalApk
            )
            Spacer(modifier = Modifier.width(8.dp))
            CircleHeaderButton(
                icon = Icons.Default.Search,
                contentDescription = "Search Apps",
                highlighted = showSearchBar,
                onClick = {
                    showSearchBar = !showSearchBar
                    if (!showSearchBar) onSearchQueryChange("")
                }
            )
        }

        Text(
            text = if (showSystemApps) "All installed packages (${filteredApps.size})" else "Ready to clean? Pick an app",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(bottom = 10.dp)
        )

        AnimatedVisibility(visible = showSearchBar) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                placeholder = { Text("Search apps or package name") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp)
            )
        }

        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (filteredApps.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No matching apps found",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 104.dp)
            ) {
                itemsIndexed(
                    items = filteredApps,
                    key = { _, app -> app.packageName },
                    contentType = { _, _ -> "app_item" }
                ) { index, app ->
                    GradientAppCard(
                        app = app,
                        gradientColors = CARD_GRADIENTS[index % CARD_GRADIENTS.size],
                        onClick = { onSelectApp(app) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CircleHeaderButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = if (highlighted) Color(0xFF0E4B5A) else Color(0xFF1E242C),
        modifier = Modifier.size(40.dp)
    ) {
        IconButton(onClick = onClick) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (highlighted) Color(0xFF34D399) else Color(0xFFE2E8F0),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun GradientAppCard(
    app: InstalledAppInfo,
    gradientColors: List<Color>,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.horizontalGradient(gradientColors))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = app.packageInfo,
                contentDescription = app.appName,
                modifier = Modifier
                    .size(50.dp)
                    .clip(RoundedCornerShape(12.dp))
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                val splitTag = if (app.splitCount > 0) "Split ×${app.splitCount + 1}" else "Single APK"
                Text(
                    text = "v${app.versionName} • ${formatFileSize(app.totalSizeBytes)} • $splitTag",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
