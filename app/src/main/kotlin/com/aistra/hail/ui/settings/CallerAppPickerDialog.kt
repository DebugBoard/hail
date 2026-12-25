package com.aistra.hail.ui.settings

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import com.aistra.hail.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.zhanghai.android.appiconloader.AppIconLoader

private enum class PickerFilter { ALL, USER, SYSTEM, SELECTED }

private data class CallerAppItem(
    val info: ApplicationInfo,
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val isLauncher: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallerAppPickerDialog(
    isWhitelist: Boolean,
    initialSelected: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
) {
    val context = LocalContext.current
    val iconSizePx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val iconCache = remember { LruCache<String, ImageBitmap>(128) }
    val iconLoader = remember(iconSizePx) {
        AppIconLoader(iconSizePx, HailData.synthesizeAdaptiveIcons, context)
    }

    var allApps by remember { mutableStateOf<List<CallerAppItem>?>(null) }
    var selected by remember { mutableStateOf(initialSelected) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(PickerFilter.ALL) }

    LaunchedEffect(Unit) {
        allApps = withContext(Dispatchers.IO) {
            val pm = app.packageManager
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val launchers = (if (HTarget.T) pm.queryIntentActivities(
                homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            ) else pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY))
                .map { it.activityInfo.packageName }.toSet()

            HPackages.getInstalledApplications()
                // Resource overlays have no code, so they cannot start anything.
                .filter { it.packageName != app.packageName && it.flags and ApplicationInfo.FLAG_HAS_CODE != 0 }
                .map { info ->
                    CallerAppItem(
                        info = info,
                        packageName = info.packageName,
                        label = info.loadLabel(pm).toString(),
                        isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                        isLauncher = info.packageName in launchers,
                    )
                }
                // Sort once using initialSelected so rows do not jump under the user's finger while tapping.
                .sortedWith(
                    compareBy(
                        { it.packageName !in initialSelected },
                        { it.isSystem && !it.isLauncher },
                        { it.label.lowercase() },
                    )
                )
        }
    }

    val displayedApps by remember(allApps, filter, query, selected) {
        derivedStateOf {
            val trimmed = query.trim()
            allApps.orEmpty().filter { item ->
                val matchesTab = when (filter) {
                    PickerFilter.ALL -> true
                    PickerFilter.USER -> !item.isSystem
                    PickerFilter.SYSTEM -> item.isSystem
                    PickerFilter.SELECTED -> item.packageName in selected
                }
                val matchesQuery = trimmed.isEmpty() ||
                    item.label.contains(trimmed, ignoreCase = true) ||
                    item.packageName.contains(trimmed, ignoreCase = true) ||
                    FuzzySearch.search(item.label, trimmed) ||
                    FuzzySearch.search(item.packageName, trimmed) ||
                    PinyinSearch.searchPinyinAll(item.label, trimmed)
                matchesTab && matchesQuery
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = stringResource(
                                    if (isWhitelist) R.string.caller_whitelist_title else R.string.caller_blacklist_title
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(R.string.msg_selected, selected.size.toString()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(imageVector = Icons.Outlined.Close, contentDescription = stringResource(android.R.string.cancel))
                        }
                    },
                    actions = {
                        if (selected.isNotEmpty()) {
                            TextButton(onClick = { selected = emptySet() }) {
                                Text(text = stringResource(R.string.action_deselect))
                            }
                        }
                        TextButton(onClick = { onConfirm(selected) }) {
                            Text(text = stringResource(android.R.string.ok))
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text(text = stringResource(R.string.action_search)) },
                    leadingIcon = { Icon(imageVector = Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(imageVector = Icons.Outlined.Close, contentDescription = stringResource(R.string.action_deselect))
                            }
                        }
                    },
                    singleLine = true,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = filter == PickerFilter.ALL,
                        onClick = { filter = PickerFilter.ALL },
                        label = { Text(text = stringResource(R.string.caller_filter_all)) },
                    )
                    FilterChip(
                        selected = filter == PickerFilter.USER,
                        onClick = { filter = PickerFilter.USER },
                        label = { Text(text = stringResource(R.string.filter_user_apps)) },
                    )
                    FilterChip(
                        selected = filter == PickerFilter.SYSTEM,
                        onClick = { filter = PickerFilter.SYSTEM },
                        label = { Text(text = stringResource(R.string.filter_system_apps)) },
                    )
                    FilterChip(
                        selected = filter == PickerFilter.SELECTED,
                        onClick = { filter = PickerFilter.SELECTED },
                        label = { Text(text = stringResource(R.string.caller_filter_selected, selected.size)) },
                    )
                }

                HorizontalDivider()

                when {
                    allApps == null -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }

                    displayedApps.isEmpty() -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.nothing_here),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(displayedApps, key = { it.packageName }) { item ->
                            val isChecked = item.packageName in selected
                            val toggle = {
                                selected = if (isChecked) selected - item.packageName else selected + item.packageName
                            }
                            CallerAppRow(
                                item = item,
                                checked = isChecked,
                                iconCache = iconCache,
                                iconLoader = iconLoader,
                                onToggle = toggle,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallerAppRow(
    item: CallerAppItem,
    checked: Boolean,
    iconCache: LruCache<String, ImageBitmap>,
    iconLoader: AppIconLoader,
    onToggle: () -> Unit,
) {
    val icon by produceState<ImageBitmap?>(initialValue = iconCache[item.packageName], key1 = item.packageName) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    (IconPack.loadIcon(item.packageName) ?: iconLoader.loadIcon(item.info, false)).asImageBitmap()
                }.getOrNull()?.also { iconCache.put(item.packageName, it) }
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            icon?.let {
                Image(bitmap = it, contentDescription = null, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}
