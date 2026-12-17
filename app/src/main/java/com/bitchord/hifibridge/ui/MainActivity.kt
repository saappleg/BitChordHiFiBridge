package com.bitchord.hifibridge.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bitchord.hifibridge.model.SelfTestStep
import com.bitchord.hifibridge.runtime.BridgeRuntime
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

private enum class BridgeTab(val label: String) {
    SERVER("Server"),
    SOURCES("Sources"),
    LOGS("Logs")
}

private val GroundedDarkScheme = darkColorScheme(
    primary = Color(0xFF2DD4BF),
    onPrimary = Color(0xFF00201C),
    background = Color(0xFF0A0C0E),
    surface = Color(0xFF111417),
    surfaceVariant = Color(0xFF181C20),
    outline = Color(0xFF2C3238),
    outlineVariant = Color(0xFF22272C)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeRuntime.init(this)
        setContent {
            MaterialTheme(colorScheme = GroundedDarkScheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BridgeRoot()
                }
            }
        }
    }
}

@Composable
private fun BridgeRoot() {
    var tab by remember { mutableStateOf(BridgeTab.SERVER) }

    Scaffold(
        bottomBar = {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    BridgeTab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = {
                                val icon = when (t) {
                                    BridgeTab.SERVER -> Icons.Filled.Home
                                    BridgeTab.SOURCES -> Icons.Filled.List
                                    BridgeTab.LOGS -> Icons.Filled.Info
                                }
                                Icon(icon, contentDescription = t.label)
                            },
                            label = { Text(t.label) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                BridgeTab.SERVER -> ServerTab()
                BridgeTab.SOURCES -> SourcesTab()
                BridgeTab.LOGS -> LogsTab()
            }
        }
    }
}

@Composable
private fun ServerTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by BridgeRuntime.config.collectAsState()
    val running by BridgeRuntime.running.collectAsState()

    var testing by remember { mutableStateOf(false) }
    var testResults by remember { mutableStateOf<List<SelfTestStep>?>(null) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun startServer() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        BridgeRuntime.startService(context)
    }

    fun copyUrl(url: String) {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("Manifest URL", url))
        Toast.makeText(context, "Copied manifest URL", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("BitChord Hi-Fi Bridge", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

        // Server Status Card
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (running) "Server Running · ${config.origin()}" else "Server Stopped",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    "Paste any manifest URL below into BitChord -> Settings -> Sources -> Add an addon.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { if (running) BridgeRuntime.stopService(context) else startServer() }) {
                        Text(if (running) "Stop Server" else "Start Server")
                    }
                    OutlinedButton(
                        enabled = running && !testing,
                        onClick = {
                            testing = true
                            scope.launch {
                                testResults = BridgeRuntime.runSelfTest()
                                testing = false
                            }
                        }
                    ) {
                        Text(if (testing) "Testing..." else "Self-Test")
                    }
                }
            }
        }

        testResults?.let { steps ->
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Self-Test Results", style = MaterialTheme.typography.titleSmall)
                    steps.forEach { step ->
                        Text(
                            text = "${if (step.ok) "[OK]" else "[FAIL]"} ${step.label}: ${step.detail}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = if (step.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        // Mode Selector
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Ranking Mode", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("quality" to "Quality", "speed" to "Speed", "auto" to "Auto").forEach { (id, label) ->
                        FilterChip(
                            selected = config.defaultMode == id,
                            onClick = { BridgeRuntime.updateConfig(config.copy(defaultMode = id)) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }

        // Addon Manifest Cards
        ManifestCard(
            title = "Unified · QOBUZ + MONOCHROME",
            subtitle = "ISRC-matched across all active sources, ranked by highest audio fidelity",
            url = config.unifiedInstallUrl(),
            onCopy = ::copyUrl
        )
        ManifestCard(
            title = "Qobuz Only",
            subtitle = "Direct Qobuz subscription · up to 24-bit/192 kHz FLAC",
            url = config.scopedInstallUrl("qobuz"),
            onCopy = ::copyUrl
        )
        ManifestCard(
            title = "Monochrome Only",
            subtitle = "Monochrome / Hi-Fi API endpoints with automatic failover",
            url = config.scopedInstallUrl("monochrome"),
            onCopy = ::copyUrl
        )
    }
}

@Composable
private fun ManifestCard(title: String, subtitle: String, url: String, onCopy: (String) -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(url, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Button(onClick = { onCopy(url) }, modifier = Modifier.padding(top = 4.dp)) {
                Text("Copy Manifest URL")
            }
        }
    }
}

@Composable
private fun SourcesTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by BridgeRuntime.config.collectAsState()

    var qobuzAppId by remember(config.qobuzAppId) { mutableStateOf(config.qobuzAppId) }
    var qobuzSecret by remember(config.qobuzSecret) { mutableStateOf(config.qobuzSecret) }
    var qobuzToken by remember(config.qobuzUserToken) { mutableStateOf(config.qobuzUserToken) }
    var qobuzEmail by remember(config.qobuzEmail) { mutableStateOf(config.qobuzEmail) }
    var qobuzPassword by remember { mutableStateOf("") }
    var qobuzStatus by remember(config.qobuzUserToken) {
        mutableStateOf(if (config.qobuzUserToken.isNotBlank()) "Linked (${config.qobuzEmail.ifBlank { "token saved" }})" else "Not linked")
    }

    var monochromeUrls by remember(config.monochromeEndpoints) {
        mutableStateOf(config.monochromeEndpoints.joinToString("\n"))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Sources", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

        // Qobuz Card
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Qobuz Subscription", style = MaterialTheme.typography.titleMedium)
                    Switch(
                        checked = config.enabledSources.contains("qobuz"),
                        onCheckedChange = { on ->
                            val updated = if (on) (config.enabledSources + "qobuz").distinct() else config.enabledSources - "qobuz"
                            BridgeRuntime.updateConfig(config.copy(enabledSources = updated))
                        }
                    )
                }
                Text("Status: $qobuzStatus", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

                OutlinedTextField(
                    value = qobuzAppId,
                    onValueChange = { qobuzAppId = it },
                    label = { Text("Qobuz App ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = qobuzSecret,
                    onValueChange = { qobuzSecret = it },
                    label = { Text("Qobuz App Secret") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = qobuzEmail,
                    onValueChange = { qobuzEmail = it },
                    label = { Text("Qobuz Email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = qobuzPassword,
                    onValueChange = { qobuzPassword = it },
                    label = { Text("Qobuz Password (for sign-in)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = qobuzToken,
                    onValueChange = { qobuzToken = it },
                    label = { Text("Or paste User Auth Token directly") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (qobuzPassword.isNotBlank() && qobuzEmail.isNotBlank()) {
                                scope.launch {
                                    qobuzStatus = "Signing in..."
                                    val res = BridgeRuntime.qobuzSource.login(qobuzEmail, qobuzPassword, qobuzAppId)
                                    res.fold(
                                        onSuccess = { token ->
                                            qobuzToken = token
                                            qobuzPassword = ""
                                            BridgeRuntime.updateConfig(
                                                config.copy(
                                                    qobuzAppId = qobuzAppId.trim(),
                                                    qobuzSecret = qobuzSecret.trim(),
                                                    qobuzEmail = qobuzEmail.trim(),
                                                    qobuzUserToken = token
                                                )
                                            )
                                            qobuzStatus = "Linked ($qobuzEmail)"
                                        },
                                        onFailure = { qobuzStatus = "Error: ${it.message}" }
                                    )
                                }
                            } else {
                                BridgeRuntime.updateConfig(
                                    config.copy(
                                        qobuzAppId = qobuzAppId.trim(),
                                        qobuzSecret = qobuzSecret.trim(),
                                        qobuzEmail = qobuzEmail.trim(),
                                        qobuzUserToken = qobuzToken.trim()
                                    )
                                )
                                Toast.makeText(context, "Qobuz credentials saved", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text(if (qobuzPassword.isNotBlank()) "Sign In & Save" else "Save Credentials")
                    }
                    OutlinedButton(
                        onClick = {
                            qobuzToken = ""
                            qobuzPassword = ""
                            BridgeRuntime.updateConfig(config.copy(qobuzUserToken = "", qobuzEmail = ""))
                            qobuzStatus = "Not linked"
                        }
                    ) {
                        Text("Clear")
                    }
                }
            }
        }

        // Monochrome Card
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Monochrome / Hi-Fi API", style = MaterialTheme.typography.titleMedium)
                    Switch(
                        checked = config.enabledSources.contains("monochrome"),
                        onCheckedChange = { on ->
                            val updated = if (on) (config.enabledSources + "monochrome").distinct() else config.enabledSources - "monochrome"
                            BridgeRuntime.updateConfig(config.copy(enabledSources = updated))
                        }
                    )
                }
                Text(
                    "One base URL per line. Queried in order with automatic failover.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = monochromeUrls,
                    onValueChange = { monochromeUrls = it },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val cleaned = monochromeUrls.lines().map { it.trim().trimEnd('/') }.filter { it.startsWith("http") }
                        BridgeRuntime.updateConfig(config.copy(monochromeEndpoints = cleaned))
                        Toast.makeText(context, "Saved ${cleaned.size} endpoint(s)", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text("Save Endpoints")
                }
            }
        }
    }
}

@Composable
private fun LogsTab() {
    val logs by BridgeRuntime.logs.collectAsState()
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Request Logs", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = { BridgeRuntime.clearLogs() }) { Text("Clear") }
        }

        if (logs.isEmpty()) {
            Text("No requests logged yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(logs) { entry ->
                    OutlinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                "${fmt.format(Date(entry.timestampMs))} · ${entry.method} ${entry.status} (${entry.durationMs}ms)",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = if (entry.status in 200..299) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                            Text(entry.path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}
