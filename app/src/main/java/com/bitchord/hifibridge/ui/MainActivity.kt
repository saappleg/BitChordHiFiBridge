package com.bitchord.hifibridge.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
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
import com.bitchord.hifibridge.sources.QobuzSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean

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

    if (showWebLogin) {
        QobuzWebLoginDialog(
            onDismiss = { showWebLogin = false },
            onCaptured = { token, email, observedAppId ->
                showWebLogin = false
                qobuzBusy = true
                qobuzStatus = "Extracting Qobuz keys & verifying stream signing..."
                scope.launch {
                    val res = BridgeRuntime.qobuzSource.completeWebLogin(
                        userAuthToken = token,
                        email = email.ifBlank { qobuzEmail },
                        observedAppId = observedAppId
                    )
                    res.fold(
                        onSuccess = { login ->
                            qobuzAppId = login.appId
                            qobuzSecret = login.appSecret
                            qobuzToken = login.userAuthToken
                            if (login.email.isNotBlank()) qobuzEmail = login.email
                            BridgeRuntime.updateConfig(
                                config.copy(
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
                            val updated = if (on) (config.enabledSources + "qobuz").distinct() else config.enabledSources - "qobuz"
                            BridgeRuntime.updateConfig(config.copy(enabledSources = updated))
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
                                            config.copy(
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
                                config.copy(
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
                        onClick = {
                            BridgeRuntime.updateConfig(
                                config.copy(
                                    qobuzAppId = qobuzAppId.trim(),
                                    qobuzSecret = qobuzSecret.trim(),
                                    qobuzUserToken = qobuzToken.trim(),
                                    qobuzEmail = qobuzEmail.trim()
                                )
                            )
                            qobuzStatus = if (qobuzToken.isNotBlank() && qobuzAppId.isNotBlank()) {
                                "Linked (manual)"
                            } else {
                                "Not linked"
                            }
                            Toast.makeText(context, "Manual credentials saved", Toast.LENGTH_SHORT).show()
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

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun QobuzWebLoginDialog(
    onDismiss: () -> Unit,
    onCaptured: (token: String, email: String, observedAppId: String?) -> Unit
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val delivered = remember { AtomicBoolean(false) }
    var progress by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var currentUrl by remember { mutableStateOf("https://play.qobuz.com/login") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun deliverOnce(token: String, email: String = "", appId: String? = null) {
        if (token.isNotBlank() && delivered.compareAndSet(false, true)) {
            mainHandler.post { onCaptured(token, email, appId) }
        }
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
                try {
                    return localStorage.getItem('localuser');
                } catch (e) {
                    return null;
                }
            })();
        """.trimIndent()

        view.evaluateJavascript(js) { raw ->
            if (raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
            runCatching {
                val decoded = ProtocolJson.parseToJsonElement(raw).jsonPrimitive.contentOrNull
                    ?: return@runCatching
                val obj = ProtocolJson.parseToJsonElement(decoded).jsonObject
                val token = obj["token"]?.jsonPrimitive?.contentOrNull
                    ?: obj["user_auth_token"]?.jsonPrimitive?.contentOrNull
                val email = obj["email"]?.jsonPrimitive?.contentOrNull
                    ?: obj["user"]?.jsonObject?.get("email")?.jsonPrimitive?.contentOrNull
                    ?: ""
                if (!token.isNullOrBlank()) {
                    deliverOnce(token = token, email = email)
                }
            }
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
                        Text("Sign in to Qobuz", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = currentUrl,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { forceDesktopViewportAndInspect(webViewRef) }) { Text("Check") }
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
                            TextButton(onClick = {
                                pageError = null
                                webViewRef?.reload()
                            }) {
                                Text("Retry")
                            }
                        }
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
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
                                    val headers = req.requestHeaders
                                    val token = headers["X-User-Auth-Token"] ?: headers["x-user-auth-token"]
                                    val appId = headers["X-App-Id"]
                                        ?: headers["x-app-id"]
                                        ?: req.url?.getQueryParameter("app_id")
                                    if (!token.isNullOrBlank()) {
                                        deliverOnce(token = token, appId = appId)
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
                )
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
