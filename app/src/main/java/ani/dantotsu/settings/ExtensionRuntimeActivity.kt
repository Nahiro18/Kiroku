package ani.dantotsu.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import ani.dantotsu.initActivity
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.themes.ThemeManager
import io.kiroku.runtime.ipc.BackendType
import io.kiroku.runtime.ipc.RuntimeState
import kotlinx.coroutines.launch

/**
 * Manages the Kiroku Extension Runtime: connection state, repositories and the extensions that
 * are installed in (or offered by) the Runtime Host app. Extension code never runs here; this
 * screen only drives the bridge SDK.
 */
class ExtensionRuntimeActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager(this).applyTheme()
        initActivity(this)
        setContent {
            MaterialTheme {
                ExtensionRuntimeScreen(onClose = { onBackPressedDispatcher.onBackPressed() })
            }
        }
        lifecycleScope.launch {
            if (ExtensionRuntime.isEnabled) ExtensionRuntime.connect()
        }
    }
}

@Composable
private fun ExtensionRuntimeScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by ExtensionRuntime.status.collectAsState()
    val extensions by ExtensionRuntime.extensions.collectAsState()
    val repositories by ExtensionRuntime.repositories.collectAsState()
    val catalogue by ExtensionRuntime.available.collectAsState()
    val busy by ExtensionRuntime.busy.collectAsState()
    val message by ExtensionRuntime.message.collectAsState()

    var enabled by remember { mutableStateOf(ExtensionRuntime.isEnabled) }
    var query by remember { mutableStateOf("") }
    var showAddRepository by remember { mutableStateOf(false) }

    val installedIds = remember(extensions) { extensions.map { it.id }.toSet() }
    val filteredCatalogue = catalogue.filter { entry ->
        query.isBlank() ||
            entry.name.contains(query, ignoreCase = true) ||
            entry.id.contains(query, ignoreCase = true)
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Extension runtime",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                }
                TextButton(onClick = onClose) { Text("Close") }
            }

            Text(stateLabel(status.state), style = MaterialTheme.typography.titleSmall)
            Text(
                text = status.info?.let {
                    "Runtime ${it.runtimeVersion} • protocol ${it.protocolVersion}"
                } ?: "Extensions run in the Runtime Host app. Install it to enable them here.",
                style = MaterialTheme.typography.bodySmall,
            )
            status.message?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            message?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { ExtensionRuntime.clearMessage() }) { Text("Dismiss") }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            ExtensionRuntime.connect()
                            ExtensionRuntime.refresh()
                        }
                    },
                ) {
                    Text(if (status.isConnected) "Refresh" else "Connect")
                }

                OutlinedButton(
                    onClick = {
                        val launch = context.packageManager
                            .getLaunchIntentForPackage(ExtensionRuntime.RUNTIME_PACKAGE)
                        val intent = launch
                            ?: Intent(Intent.ACTION_VIEW, Uri.parse(ExtensionRuntime.RUNTIME_RELEASES_URL))
                        runCatching { context.startActivity(intent) }
                    },
                ) {
                    Text(
                        if (status.state == RuntimeState.NOT_INSTALLED) "Get runtime"
                        else "Open runtime"
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Use runtime sources", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Runtime extensions appear next to the built-in anime sources.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        ExtensionRuntime.setEnabled(it)
                    },
                )
            }

            LazyColumn(modifier = Modifier.weight(1f)) {
                item {
                    SectionHeader(
                        title = "Repositories (${repositories.size})",
                        actionLabel = "Add",
                        enabled = !busy,
                        onAction = { showAddRepository = true },
                    )
                }
                if (repositories.isEmpty()) {
                    item { EmptyRow("No repository is configured in the runtime.") }
                }
                items(repositories, key = { "repo-${it.id}" }) { repository ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(repository.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = repository.url,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                            )
                        }
                        if (!repository.isBuiltIn) {
                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    scope.launch { ExtensionRuntime.removeRepository(repository.id) }
                                },
                            ) { Text("Remove") }
                        }
                    }
                    HorizontalDivider()
                }

                item {
                    SectionHeader(
                        title = "Installed (${extensions.size})",
                        actionLabel = "Rescan",
                        enabled = !busy,
                        onAction = { scope.launch { ExtensionRuntime.reloadExtensions() } },
                    )
                }
                if (extensions.isEmpty()) {
                    item { EmptyRow("No extension is installed in the runtime.") }
                }
                items(extensions, key = { "installed-${it.id}" }) { extension ->
                    ExtensionRow(
                        title = extension.metadata.name,
                        subtitle = buildString {
                            append(extension.metadata.versionName)
                            extension.metadata.language?.takeIf { it.isNotBlank() }?.let {
                                append(" • ").append(it)
                            }
                            append(" • ").append(extension.backend.name.lowercase())
                            append(" • ").append(extension.sources.size).append(" source(s)")
                        },
                        actionLabel = "Remove",
                        enabled = !busy,
                        onAction = {
                            scope.launch { ExtensionRuntime.uninstallExtension(extension.id) }
                        },
                        extraLabel = if (extension.isUpdateAvailable) "Update" else null,
                        onExtra = { scope.launch { ExtensionRuntime.updateExtension(extension.id) } },
                    )
                }

                item {
                    SectionHeader(
                        title = "Available (${catalogue.size})",
                        actionLabel = "Load catalogue",
                        enabled = !busy,
                        onAction = { scope.launch { ExtensionRuntime.loadCatalog() } },
                    )
                }
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Filter") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (filteredCatalogue.isEmpty()) {
                    item {
                        EmptyRow(
                            if (catalogue.isEmpty()) "Load the catalogue to install extensions."
                            else "No extension matches the filter."
                        )
                    }
                }
                items(filteredCatalogue, key = { "available-${it.repositoryId}-${it.id}" }) { entry ->
                    ExtensionRow(
                        title = entry.name,
                        subtitle = buildString {
                            append(entry.versionName)
                            entry.language?.takeIf { it.isNotBlank() }?.let {
                                append(" • ").append(it)
                            }
                            append(" • ").append(entry.backend.name.lowercase())
                        },
                        actionLabel = if (installedIds.contains(entry.id)) "Reinstall" else "Install",
                        enabled = !busy,
                        onAction = {
                            scope.launch { ExtensionRuntime.installExtension(entry.id) }
                        },
                    )
                }
            }
        }
    }

    if (showAddRepository) {
        AddRepositoryDialog(
            onDismiss = { showAddRepository = false },
            onAdd = { url, backend ->
                showAddRepository = false
                scope.launch { ExtensionRuntime.addRepository(url, backend) }
            },
        )
    }
}

@Composable
private fun AddRepositoryDialog(
    onDismiss: () -> Unit,
    onAdd: (String, BackendType) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var backend by remember { mutableStateOf(BackendType.ANIYOMI) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add repository") },
        text = {
            Column {
                Text(
                    "Aniyomi index URL, or a CloudStream owner/repo shorthand.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Index URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Backend: ${backend.name.lowercase()}",
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            backend = if (backend == BackendType.ANIYOMI) {
                                BackendType.CLOUDSTREAM
                            } else {
                                BackendType.ANIYOMI
                            }
                        },
                    ) { Text("Switch") }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = url.isNotBlank(),
                onClick = { onAdd(url.trim(), backend) },
            ) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun SectionHeader(
    title: String,
    actionLabel: String? = null,
    enabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 4.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            TextButton(enabled = enabled, onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun ExtensionRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    enabled: Boolean,
    onAction: () -> Unit,
    extraLabel: String? = null,
    onExtra: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        if (extraLabel != null && onExtra != null) {
            TextButton(enabled = enabled, onClick = onExtra) { Text(extraLabel) }
        }
        TextButton(enabled = enabled, onClick = onAction) { Text(actionLabel) }
    }
    HorizontalDivider()
}

@Composable
private fun EmptyRow(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

private fun stateLabel(state: RuntimeState): String = when (state) {
    RuntimeState.IDLE -> "Not connected"
    RuntimeState.NOT_INSTALLED -> "Runtime host not installed"
    RuntimeState.INCOMPATIBLE -> "Runtime version incompatible"
    RuntimeState.CONNECTING -> "Connecting…"
    RuntimeState.CONNECTED -> "Connected"
    RuntimeState.DISCONNECTED -> "Disconnected"
    RuntimeState.FAILED -> "Runtime unavailable"
}
