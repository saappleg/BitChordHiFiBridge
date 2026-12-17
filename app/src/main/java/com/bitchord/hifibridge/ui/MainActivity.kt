package com.bitchord.hifibridge.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.bitchord.hifibridge.model.ProtocolJson
import com.bitchord.hifibridge.model.SelfTestStep
import com.bitchord.hifibridge.runtime.BridgeRuntime
import com.bitchord.hifibridge.sources.QobuzLoginResult
import com.bitchord.hifibridge.sources.QobuzSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
    var qobuzBusy by remember { mutableStateOf(false) }
    var showWebLogin by remember { mutableStateOf(false) }
    var showManualFields by remember { mutableStateOf(false) }
    var qobuzStatus by remember(config.qobuzUserToken, config.qobuzEmail) {
        mutableStateOf(
            if (config.qobuzUserToken.isNotBlank() && config.qobuzAppId.isNotBlank()) {
                "Linked (${config.qobuzEmail.ifBlank { "session saved" }})"
            } else {
                "Not linked"
            }
        )
    }

    var monochromeUrls by remember(config.monochromeEndpoints) {
        mutableStateOf(config.monochromeEndpoints.joinToString("\n"))
    }
    var monochromeSession by remember(config.monochromeSessionToken) {
        mutableStateOf(config.monochromeSessionToken)
    }
    var showMonochromeLogin by remember { mutableStateOf(false) }
    var showMonochromeManual by remember { mutableStateOf(false) }

    if (showWebLogin) {
        QobuzWebLoginDialog(
            initialEmail = qobuzEmail,
            onDismiss = { showWebLogin = false },
            onVerified = { login ->
                showWebLogin = false
                qobuzAppId = login.appId
                qobuzSecret = login.appSecret
                qobuzToken = login.userAuthToken
                if (login.email.isNotBlank()) qobuzEmail = login.email
                BridgeRuntime.updateConfig(
                    BridgeRuntime.config.value.copy(
                        qobuzAppId = login.appId,
                        qobuzSecret = login.appSecret,
                        qobuzUserToken = login.userAuthToken,
                        qobuzEmail = login.email
                    )
                )
                qobuzStatus = "Linked (${login.email.ifBlank { "verified" }})"
                Toast.makeText(context, "Qobuz linked!", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showMonochromeLogin) {
        MonochromeWebLoginDialog(
            onDismiss = { showMonochromeLogin = false },
            onCaptured = { sessionToken ->
                showMonochromeLogin = false
                val cleaned = normalizeMonochromeSessionInput(sessionToken)
                monochromeSession = cleaned
                BridgeRuntime.updateConfig(
                    BridgeRuntime.config.value.copy(monochromeSessionToken = cleaned)
                )
                Toast.makeText(context, "Monochrome session saved!", Toast.LENGTH_SHORT).show()
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Sources", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Qobuz Subscription", style = MaterialTheme.typography.titleMedium)
                    Switch(
                        checked = config.enabledSources.contains("qobuz"),
                        onCheckedChange = { on ->
                            val current = BridgeRuntime.config.value
                            val updated = if (on) (current.enabledSources + "qobuz").distinct() else current.enabledSources - "qobuz"
                            BridgeRuntime.updateConfig(current.copy(enabledSources = updated))
                        }
                    )
                }
                Text("Status: $qobuzStatus", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

                Button(
                    enabled = !qobuzBusy,
                    onClick = { showWebLogin = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (qobuzBusy) "Linking Qobuz..." else "Sign in with Qobuz (Browser)")
                }

                Text(
                    "Recommended — handles Qobuz captchas, 2FA, and automatically extracts your App ID and signing secret.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text("Or sign in with email & password", style = MaterialTheme.typography.labelLarge)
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
                    label = { Text("Qobuz Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !qobuzBusy && qobuzEmail.isNotBlank() && qobuzPassword.isNotBlank(),
                        onClick = {
                            qobuzBusy = true
                            qobuzStatus = "Fetching Qobuz keys & signing in (may take ~15s)..."
                            scope.launch {
                                val res = BridgeRuntime.qobuzSource.autoLogin(
                                    email = qobuzEmail,
                                    passwordPlain = qobuzPassword,
                                    overrideAppId = qobuzAppId,
                                    overrideSecret = qobuzSecret
                                )
                                res.fold(
                                    onSuccess = { login ->
                                        qobuzAppId = login.appId
                                        qobuzSecret = login.appSecret
                                        qobuzToken = login.userAuthToken
                                        qobuzPassword = ""
                                        BridgeRuntime.updateConfig(
                                            BridgeRuntime.config.value.copy(
                                                qobuzAppId = login.appId,
                                                qobuzSecret = login.appSecret,
                                                qobuzUserToken = login.userAuthToken,
                                                qobuzEmail = login.email
                                            )
                                        )
                                        qobuzStatus = "Linked (${login.email})"
                                        Toast.makeText(context, "Qobuz linked!", Toast.LENGTH_SHORT).show()
                                    },
                                    onFailure = { err ->
                                        qobuzStatus = "Error: ${err.message}"
                                    }
                                )
                                qobuzBusy = false
                            }
                        }
                    ) {
                        Text("Sign In")
                    }
                    OutlinedButton(
                        enabled = !qobuzBusy,
                        onClick = {
                            qobuzToken = ""
                            qobuzPassword = ""
                            qobuzAppId = ""
                            qobuzSecret = ""
                            BridgeRuntime.updateConfig(
                                BridgeRuntime.config.value.copy(
                                    qobuzAppId = "",
                                    qobuzSecret = "",
                                    qobuzUserToken = "",
                                    qobuzEmail = ""
                                )
                            )
                            qobuzStatus = "Not linked"
                        }
                    ) {
                        Text("Disconnect")
                    }
                }

                TextButton(
                    onClick = { showManualFields = !showManualFields },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(if (showManualFields) "Hide manual credentials" else "Advanced: manual App ID / Secret / Token")
                }

                if (showManualFields) {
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
                        value = qobuzToken,
                        onValueChange = { qobuzToken = it },
                        label = { Text("User Auth Token") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        enabled = !qobuzBusy,
                        onClick = {
                            val rawTokenInput = qobuzToken.trim()
                            val parsedLocalUser = if (rawTokenInput.startsWith("{")) {
                                parseQobuzStorageResult(rawTokenInput, qobuzAppId.trim().ifBlank { null })
                            } else null
                            val cleanToken = parsedLocalUser?.token ?: rawTokenInput
                            val cleanEmail = qobuzEmail.trim().ifBlank { parsedLocalUser?.email.orEmpty() }
                            val cleanAppId = qobuzAppId.trim().ifBlank { parsedLocalUser?.appId.orEmpty() }
                            val cleanSecret = qobuzSecret.trim()

                            if (cleanToken.isNotBlank() && (cleanAppId.isBlank() || cleanSecret.isBlank())) {
                                qobuzBusy = true
                                qobuzStatus = "Verifying token & extracting Qobuz keys..."
                                scope.launch {
                                    BridgeRuntime.qobuzSource.completeWebLogin(
                                        userAuthToken = cleanToken,
                                        email = cleanEmail,
                                        observedAppId = cleanAppId.ifBlank { null }
                                    ).fold(
                                        onSuccess = { login ->
                                            qobuzAppId = login.appId
                                            qobuzSecret = login.appSecret
                                            qobuzToken = login.userAuthToken
                                            if (login.email.isNotBlank()) qobuzEmail = login.email
                                            BridgeRuntime.updateConfig(
                                                BridgeRuntime.config.value.copy(
                                                    qobuzAppId = login.appId,
                                                    qobuzSecret = login.appSecret,
                                                    qobuzUserToken = login.userAuthToken,
                                                    qobuzEmail = login.email
                                                )
                                            )
                                            qobuzStatus = "Linked (${login.email.ifBlank { "verified" }})"
                                            Toast.makeText(context, "Qobuz linked!", Toast.LENGTH_SHORT).show()
                                        },
                                        onFailure = { err ->
                                            qobuzStatus = "Error: ${err.message}"
                                        }
                                    )
                                    qobuzBusy = false
                                }
                            } else {
                                qobuzToken = cleanToken
                                qobuzAppId = cleanAppId
                                qobuzEmail = cleanEmail
                                BridgeRuntime.updateConfig(
                                    BridgeRuntime.config.value.copy(
                                        qobuzAppId = cleanAppId,
                                        qobuzSecret = cleanSecret,
                                        qobuzUserToken = cleanToken,
                                        qobuzEmail = cleanEmail
                                    )
                                )
                                qobuzStatus = if (cleanToken.isNotBlank() && cleanAppId.isNotBlank()) {
                                    "Linked (manual)"
                                } else {
                                    "Not linked"
                                }
                                Toast.makeText(context, "Manual credentials saved", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text("Save Manual Credentials")
                    }
                }
            }
        }

        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Monochrome / Hi-Fi API", style = MaterialTheme.typography.titleMedium)
                    Switch(
                        checked = config.enabledSources.contains("monochrome"),
                        onCheckedChange = { on ->
                            val current = BridgeRuntime.config.value
                            val updated = if (on) (current.enabledSources + "monochrome").distinct() else current.enabledSources - "monochrome"
                            BridgeRuntime.updateConfig(current.copy(enabledSources = updated))
                        }
                    )
                }

                val hasMonoSession = config.monochromeSessionToken.isNotBlank()
                Text(
                    text = if (hasMonoSession) {
                        "Session: Linked (conductor playback enabled)"
                    } else {
                        "Session: Not linked (search works; playback requires s=)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasMonoSession) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { showMonochromeLogin = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Sign in with Monochrome")
                    }
                    OutlinedButton(
                        enabled = hasMonoSession || monochromeSession.isNotBlank(),
                        onClick = {
                            monochromeSession = ""
                            BridgeRuntime.updateConfig(
                                BridgeRuntime.config.value.copy(monochromeSessionToken = "")
                            )
                            Toast.makeText(context, "Monochrome session cleared", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("Clear Session")
                    }
                }

                Text(
                    "Opens monochrome.st — sign in to capture your playback session automatically (or play any track to capture s=).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                TextButton(
                    onClick = { showMonochromeManual = !showMonochromeManual },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        if (showMonochromeManual) {
                            "Hide manual session token"
                        } else {
                            "Advanced: manual session token (s=)"
                        }
                    )
                }

                if (showMonochromeManual) {
                    Text(
                        "Paste the raw s= token, a conductor.monochrome.st URL, or localStorage 'playback-session' JSON.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = monochromeSession,
                        onValueChange = { monochromeSession = it },
                        label = { Text("Session Token (s=) or playback-session JSON") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val cleaned = normalizeMonochromeSessionInput(monochromeSession)
                                monochromeSession = cleaned
                                BridgeRuntime.updateConfig(
                                    BridgeRuntime.config.value.copy(monochromeSessionToken = cleaned)
                                )
                                Toast.makeText(
                                    context,
                                    if (cleaned.isNotBlank()) "Monochrome session saved" else "Monochrome session cleared",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) {
                            Text("Save Session Token")
                        }
                        TextButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://monochrome.st")))
                                }
                            }
                        ) {
                            Text("Open monochrome.st")
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    "Endpoints (one base URL per line, queried in order with automatic failover):",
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
                        BridgeRuntime.updateConfig(BridgeRuntime.config.value.copy(monochromeEndpoints = cleaned))
                        Toast.makeText(context, "Saved ${cleaned.size} endpoint(s)", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text("Save Endpoints")
                }
            }
        }
    }
}

private data class QobuzCapturedAuth(
    val token: String,
    val email: String = "",
    val appId: String? = null
)

private fun headerIgnoreCase(headers: Map<String, String>?, name: String): String? =
    headers?.entries?.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

private fun normalizeMonochromeSessionInput(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return ""
    if (trimmed.startsWith("{")) {
        val parsed = runCatching { ProtocolJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        val fromJson = (parsed?.get("session") as? JsonPrimitive)?.contentOrNull?.trim()
        if (!fromJson.isNullOrBlank()) return fromJson
    }
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        return trimmed.toHttpUrlOrNull()?.queryParameter("s")?.trim().orEmpty()
    }
    return trimmed.removePrefix("s=").trim()
}

private fun extractMonochromeSessionFromUrl(uri: Uri?): String? {
    val u = uri ?: return null
    val host = u.host?.lowercase(Locale.US) ?: return null
    val path = u.path?.lowercase(Locale.US).orEmpty()
    val isConductor = host == "conductor.monochrome.st" ||
        (host.endsWith("monochrome.st") && (path.contains("/v2/play") || path.contains("/v2/lyrics")))
    if (!isConductor) return null
    return u.getQueryParameter("s")?.trim()?.takeIf { it.isNotBlank() }
}

private fun extractMonochromeSessionFromUrlString(rawUrl: String): String? {
    val parsed = rawUrl.toHttpUrlOrNull() ?: return null
    val host = parsed.host.lowercase(Locale.US)
    val path = parsed.encodedPath.lowercase(Locale.US)
    val isConductor = host == "conductor.monochrome.st" ||
        (host.endsWith("monochrome.st") && (path.contains("/v2/play") || path.contains("/v2/lyrics")))
    if (!isConductor) return null
    return parsed.queryParameter("s")?.trim()?.takeIf { it.isNotBlank() }
}

private fun unwrapJsonElement(raw: String): JsonElement? {
    val trimmed = raw.trim()
    if (trimmed.isBlank() || trimmed == "null") return null
    var current: JsonElement = runCatching { ProtocolJson.parseToJsonElement(trimmed) }.getOrNull() ?: return null
    // evaluateJavascript wraps string returns as a JSON string, sometimes double-encoded.
    repeat(2) {
        val prim = current as? JsonPrimitive ?: return current
        if (!prim.isString) return current
        val inner = prim.contentOrNull?.trim().orEmpty()
        if (inner.startsWith("{") || inner.startsWith("[")) {
            current = runCatching { ProtocolJson.parseToJsonElement(inner) }.getOrNull() ?: return current
        } else {
            return current
        }
    }
    return current
}

private fun parseQobuzStorageResult(raw: String, fallbackAppId: String?): QobuzCapturedAuth? {
    val root = unwrapJsonElement(raw) ?: return null
    var foundToken: String? = null
    var foundEmail: String? = null
    var foundAppId: String? = null

    fun inspectElement(el: JsonElement, depth: Int) {
        if (depth > 4) return
        when (el) {
            is JsonPrimitive -> {
                if (el.isString) {
                    val str = el.contentOrNull?.trim().orEmpty()
                    if (str.startsWith("{") || str.startsWith("[")) {
                        runCatching { ProtocolJson.parseToJsonElement(str) }.getOrNull()?.let {
                            inspectElement(it, depth + 1)
                        }
                    }
                }
            }
            is JsonArray -> {
                el.forEach { inspectElement(it, depth + 1) }
            }
            is JsonObject -> {
                if (foundToken == null) {
                    foundToken = listOf("user_auth_token", "userAuthToken", "auth_token", "token")
                        .firstNotNullOfOrNull { key ->
                            (el[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                        }
                }
                if (foundEmail == null) {
                    foundEmail = listOf("email", "user_email")
                        .firstNotNullOfOrNull { key ->
                            (el[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it.contains("@") }
                        }
                }
                if (foundAppId == null) {
                    foundAppId = listOf("app_id", "appId")
                        .firstNotNullOfOrNull { key ->
                            (el[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
                        }
                }
                el.values.forEach { child ->
                    if (child is JsonObject || child is JsonArray || child is JsonPrimitive) {
                        inspectElement(child, depth + 1)
                    }
                }
            }
        }
    }

    inspectElement(root, 0)
    val token = foundToken?.takeIf { it.isNotBlank() } ?: return null
    return QobuzCapturedAuth(
        token = token,
        email = foundEmail.orEmpty(),
        appId = foundAppId ?: fallbackAppId
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebLoginDialogScaffold(
    title: String,
    subtitle: String,
    progress: Int,
    pageError: String?,
    statusBanner: String? = null,
    onCheck: () -> Unit,
    onReset: (() -> Unit)? = null,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    webViewFactory: (Context) -> WebView
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (onReset != null) {
                            TextButton(onClick = onReset) { Text("Reset") }
                        }
                        TextButton(onClick = onCheck) { Text("Check") }
                        TextButton(onClick = onDismiss) { Text("Cancel") }
                    }
                }

                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }

                statusBanner?.let { banner ->
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                pageError?.let { err ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Load error: $err",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onRetry) { Text("Retry") }
                        }
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = webViewFactory
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun QobuzWebLoginDialog(
    initialEmail: String,
    onDismiss: () -> Unit,
    onVerified: (QobuzLoginResult) -> Unit
) {
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val delivered = remember { AtomicBoolean(false) }
    val verifying = remember { AtomicBoolean(false) }
    val rejectedTokens = remember { Collections.synchronizedSet(mutableSetOf<String>()) }
    val observedAppIdRef = remember { AtomicReference<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var currentUrl by remember { mutableStateOf("https://play.qobuz.com/login") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun verifyAndDeliver(token: String, email: String = "", appId: String? = null) {
        val cleanToken = token.trim()
        if (cleanToken.isBlank() || delivered.get() || rejectedTokens.contains(cleanToken)) return
        if (!verifying.compareAndSet(false, true)) return

        val cleanAppId = appId?.trim()?.takeIf { it.isNotBlank() } ?: observedAppIdRef.get()
        val cleanEmail = email.trim().ifBlank { initialEmail.trim() }

        mainHandler.post {
            if (!delivered.get()) {
                statusBanner = "Verifying Qobuz session..."
            }
        }

        scope.launch {
            try {
                val res = BridgeRuntime.qobuzSource.completeWebLogin(
                    userAuthToken = cleanToken,
                    email = cleanEmail,
                    observedAppId = cleanAppId
                )
                res.fold(
                    onSuccess = { login ->
                        if (delivered.compareAndSet(false, true)) {
                            mainHandler.post { onVerified(login) }
                        }
                    },
                    onFailure = { err ->
                        rejectedTokens.add(cleanToken)
                        mainHandler.post {
                            if (!delivered.get()) {
                                val msg = err.message ?: "Verification failed"
                                statusBanner = if (msg.contains("401") || msg.contains("403")) {
                                    "Ignored expired/invalid token — please sign in on Qobuz below."
                                } else {
                                    "Verification failed: $msg"
                                }
                                webViewRef?.evaluateJavascript(
                                    "try { localStorage.removeItem('localuser'); sessionStorage.removeItem('localuser'); } catch (e) {}",
                                    null
                                )
                            }
                        }
                    }
                )
            } finally {
                verifying.set(false)
            }
        }
    }

    fun resetWebSession() {
        rejectedTokens.clear()
        statusBanner = "Cleared browser Qobuz session — sign in fresh below."
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
        }
        webViewRef?.evaluateJavascript(
            "try { localStorage.clear(); sessionStorage.clear(); } catch (e) {}",
            null
        )
        webViewRef?.loadUrl("https://play.qobuz.com/login")
    }

    fun forceDesktopViewportAndInspect(view: WebView?) {
        if (view == null || delivered.get()) return
        val js = """
            (function() {
                try {
                    var meta = document.querySelector('meta[name="viewport"]');
                    if (!meta) {
                        meta = document.createElement('meta');
                        meta.name = 'viewport';
                        document.head.appendChild(meta);
                    }
                    meta.setAttribute('content', 'width=1280, initial-scale=0.35, maximum-scale=2.0, user-scalable=yes');
                    document.documentElement.style.minWidth = '1280px';
                    document.body.style.minWidth = '1280px';
                } catch (e) {}
                var out = {};
                function scanStorage(storage) {
                    if (!storage) return null;
                    try {
                        var direct = storage.getItem('localuser');
                        if (direct) {
                            try { return JSON.parse(direct); } catch (e) { return direct; }
                        }
                        for (var i = 0; i < storage.length; i++) {
                            var k = storage.key(i);
                            if (!k) continue;
                            if (/user|qobuz|auth|session|account/i.test(k)) {
                                var v = storage.getItem(k);
                                if (!v) continue;
                                if (v.indexOf('user_auth_token') !== -1 || v.indexOf('auth_token') !== -1 || (v.indexOf('token') !== -1 && v.indexOf('@') !== -1)) {
                                    try { return JSON.parse(v); } catch (e) { return { key: k, value: v }; }
                                }
                            }
                        }
                    } catch (e) {}
                    return null;
                }
                var found = scanStorage(window.localStorage) || scanStorage(window.sessionStorage);
                if (!found) return null;
                out.payload = found;
                return out;
            })();
        """.trimIndent()

        view.evaluateJavascript(js) { raw ->
            if (raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
            val parsed = parseQobuzStorageResult(raw, observedAppIdRef.get()) ?: return@evaluateJavascript
            parsed.appId?.let { observedAppIdRef.compareAndSet(null, it) }
            verifyAndDeliver(token = parsed.token, email = parsed.email, appId = parsed.appId)
        }
    }

    LaunchedEffect(webViewRef) {
        while (!delivered.get()) {
            delay(1500)
            forceDesktopViewportAndInspect(webViewRef)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    WebLoginDialogScaffold(
        title = "Sign in to Qobuz",
        subtitle = currentUrl,
        progress = progress,
        pageError = pageError,
        statusBanner = statusBanner,
        onCheck = {
            rejectedTokens.clear()
            forceDesktopViewportAndInspect(webViewRef)
        },
        onReset = { resetWebSession() },
        onRetry = {
            pageError = null
            webViewRef?.reload()
        },
        onDismiss = onDismiss
    ) { ctx ->
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.WHITE)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = false
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = QobuzSource.DESKTOP_UA
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progress = newProgress
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    val host = req.url?.host.orEmpty()
                    if (host.endsWith("qobuz.com", ignoreCase = true)) {
                        val headers = req.requestHeaders
                        val appId = headerIgnoreCase(headers, "X-App-Id")
                            ?: req.url?.getQueryParameter("app_id")
                        if (!appId.isNullOrBlank()) {
                            observedAppIdRef.set(appId.trim())
                        }
                        val token = headerIgnoreCase(headers, "X-User-Auth-Token")
                            ?: req.url?.getQueryParameter("user_auth_token")
                        if (!token.isNullOrBlank()) {
                            verifyAndDeliver(token = token, appId = appId)
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) currentUrl = url
                    forceDesktopViewportAndInspect(view)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        pageError = error?.description?.toString() ?: "Unknown network error"
                    }
                }
            }

            webViewRef = this
            loadUrl("https://play.qobuz.com/login")
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MonochromeWebLoginDialog(
    onDismiss: () -> Unit,
    onCaptured: (sessionToken: String) -> Unit
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val delivered = remember { AtomicBoolean(false) }
    var progress by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var currentUrl by remember { mutableStateOf("https://monochrome.st") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun deliverOnce(token: String) {
        val clean = token.trim()
        if (clean.isNotBlank() && delivered.compareAndSet(false, true)) {
            mainHandler.post { onCaptured(clean) }
        }
    }

    fun inspectMonochromeResources(view: WebView?) {
        if (view == null || delivered.get()) return
        val js = """
            (function() {
                try {
                    var ps = localStorage.getItem('playback-session') || sessionStorage.getItem('playback-session');
                    if (ps) {
                        var parsed = JSON.parse(ps);
                        if (parsed && typeof parsed.session === 'string' && parsed.session.trim().length > 0) {
                            return { session: parsed.session.trim() };
                        }
                    }
                } catch (e) {}
                try {
                    var entries = performance.getEntriesByType('resource') || [];
                    for (var i = entries.length - 1; i >= 0; i--) {
                        var name = entries[i] && entries[i].name;
                        if (name && name.indexOf('conductor.monochrome.st') !== -1 && name.indexOf('s=') !== -1) {
                            return { url: name };
                        }
                    }
                } catch (e) {}
                return null;
            })();
        """.trimIndent()
        view.evaluateJavascript(js) { raw ->
            if (raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
            val el = unwrapJsonElement(raw) ?: return@evaluateJavascript
            when (el) {
                is JsonObject -> {
                    val session = (el["session"] as? JsonPrimitive)?.contentOrNull?.trim()
                    if (!session.isNullOrBlank()) {
                        deliverOnce(session)
                        return@evaluateJavascript
                    }
                    val urlStr = (el["url"] as? JsonPrimitive)?.contentOrNull
                    if (!urlStr.isNullOrBlank()) {
                        extractMonochromeSessionFromUrlString(urlStr)?.let(::deliverOnce)
                    }
                }
                is JsonPrimitive -> {
                    el.contentOrNull?.let { extractMonochromeSessionFromUrlString(it)?.let(::deliverOnce) }
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(webViewRef) {
        while (!delivered.get()) {
            delay(1500)
            inspectMonochromeResources(webViewRef)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    WebLoginDialogScaffold(
        title = "Sign in to Monochrome",
        subtitle = currentUrl,
        progress = progress,
        pageError = pageError,
        onCheck = { inspectMonochromeResources(webViewRef) },
        onRetry = {
            pageError = null
            webViewRef?.reload()
        },
        onDismiss = onDismiss
    ) { ctx ->
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.BLACK)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progress = newProgress
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    extractMonochromeSessionFromUrl(req.url)?.let(::deliverOnce)
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) currentUrl = url
                    inspectMonochromeResources(view)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        pageError = error?.description?.toString() ?: "Unknown network error"
                    }
                }
            }

            webViewRef = this
            loadUrl("https://monochrome.st")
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
