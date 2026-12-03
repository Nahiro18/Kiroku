package ani.dantotsu.settings

import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import ani.dantotsu.initActivity
import ani.dantotsu.openLinkInBrowser
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.themes.ThemeManager
import com.universalruntime.sdk.RuntimeState
import kotlinx.coroutines.launch

/**
 * Manages the AnymeX extension runtime: connection state, the loaded runtime version and the
 * sources installed in it.
 *
 * Extension code never runs here. It runs inside the unmodified upstream `anymex_runtime_host.apk`
 * that the runtime loads in this process — the same runtime AnymeX uses, so this screen only drives
 * the Kotlin SDK on top of it.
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
    val scope = rememberCoroutineScope()
    val state by ExtensionRuntime.state.collectAsState()
    val sources by ExtensionRuntime.sources.collectAsState()
    val busy by ExtensionRuntime.busy.collectAsState()
    val message by ExtensionRuntime.message.collectAsState()

    var enabled by remember { mutableStateOf(ExtensionRuntime.isEnabled) }
    var query by remember { mutableStateOf("") }

    val installExtension = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) scope.launch { ExtensionRuntime.install(uri) }
    }

    val filtered = remember(sources, query) {
        if (query.isBlank()) sources
        else sources.filter { source ->
            source.name.contains(query, ignoreCase = true) ||
                source.language.contains(query, ignoreCase = true) ||
                source.packageName?.contains(query, ignoreCase = true) == true
        }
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

            Text(stateLabel(state), style = MaterialTheme.typography.titleSmall)

            val ready = state as? RuntimeState.Ready
            if (ready != null) {
                Text(
                    text = buildString {
                        append("AnymeX runtime ${ready.info.artifact.tag}")
                        ready.info.artifact.versionName?.let { append(" • host $it") }
                        append(" • ${ready.info.hostMethodCount} methods")
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (state is RuntimeState.Failed) {
                Text(
                    text = (state as RuntimeState.Failed).failure.message ?: "Unknown failure",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    text = "The runtime is downloaded once from the pinned upstream release and " +
                        "then reused from app storage.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Enable runtime sources",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { value ->
                        enabled = value
                        ExtensionRuntime.setEnabled(value)
                    },
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { scope.launch { ExtensionRuntime.connect() } },
                    enabled = !busy,
                ) {
                    Text(if (ExtensionRuntime.isReady()) "Reconnect" else "Connect")
                }
                OutlinedButton(
                    onClick = { scope.launch { ExtensionRuntime.refresh() } },
                    enabled = !busy,
                ) { Text("Refresh") }
                OutlinedButton(
                    onClick = {
                        installExtension.launch(arrayOf("application/vnd.android.package-archive"))
                    },
                    enabled = !busy,
                ) { Text("Install APK") }
            }

            message?.let { text ->
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { ExtensionRuntime.clearMessage() }) { Text("Dismiss") }
                }
            }

            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Filter installed sources") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            Text(
                text = "${filtered.size} of ${sources.size} installed sources",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )

            HorizontalDivider(Modifier.padding(vertical = 4.dp))

            LazyColumn(modifier = Modifier.weight(1f)) {
                items(filtered, key = { it.sourceId + it.packageName }) { source ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = source.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = buildList {
                                    if (source.language.isNotBlank()) add(source.language)
                                    source.version?.let { add("v$it") }
                                    source.packageName?.let { add(it) }
                                    if (source.isNsfw) add("NSFW")
                                }.joinToString(" • "),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (source.packageName != null) {
                            TextButton(
                                onClick = { scope.launch { ExtensionRuntime.uninstall(source) } },
                                enabled = !busy,
                            ) { Text("Remove") }
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Extensions are executed by the unmodified AnymeX runtime " +
                            "AnymeXExtensionRuntimeBridge by RyanYuuki, loaded through the " +
                            "universal-anymex-kotlin SDK by saizenasato. Installed APKs live " +
                            "in the folder the runtime scans; video URLs and headers come " +
                            "straight from its extractors. Downloads: " +
                            ExtensionRuntime.RUNTIME_RELEASES_URL,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { openLinkInBrowser(ExtensionRuntime.UPSTREAM_REPOSITORY) },
                        ) { Text("Runtime bridge · RyanYuuki") }
                        TextButton(
                            onClick = { openLinkInBrowser(ExtensionRuntime.KOTLIN_SDK_REPOSITORY) },
                        ) { Text("Kotlin SDK · saizenasato") }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

private fun stateLabel(state: RuntimeState): String = when (state) {
    RuntimeState.Disconnected -> "Not connected"
    is RuntimeState.Preparing -> buildString {
        append(state.stage)
        state.progress?.let { append(" ${(it * 100).toInt()}%") }
    }
    RuntimeState.LoadingHost -> "Loading the AnymeX runtime"
    is RuntimeState.Ready -> "Ready"
    is RuntimeState.Failed -> "Runtime unavailable"
}
