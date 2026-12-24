package cn.rok.oneline.standalone

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[PracticeViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            MaterialTheme(colorScheme = OneLineColors) {
                val state by model.state.collectAsStateWithLifecycle()
                val connection by model.connectionStatus.collectAsStateWithLifecycle()
                var showSettings by remember { mutableStateOf(false) }
                var showHistory by remember { mutableStateOf(false) }
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    if (!it) model.reportPermissionDenied()
                }

                OneLineScreen(
                    state = state,
                    connection = connection,
                    onCheckConnection = { model.refreshConnection(test = true) },
                    onHistory = { showHistory = true },
                    onSettings = { showSettings = true },
                    onHold = {
                        when {
                            state.mode == null -> {
                                showSettings = true
                                false
                            }
                            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> {
                                permission.launch(Manifest.permission.RECORD_AUDIO)
                                false
                            }
                            else -> model.startRecording()
                        }
                    },
                    onRelease = model::finishRecording,
                    onCancel = model::cancelRecording,
                    onReplay = model::replay,
                    onRetry = model::retry,
                )

                if (showSettings) ConnectionDialog(model) { showSettings = false }
                if (showHistory) HistoryDialog(model) { showHistory = false }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.screenStarted()
    }

    override fun onStop() {
        model.screenStopped()
        super.onStop()
    }
}

private val Ink = Color(0xFF172E29)
private val Green = Color(0xFF155D4D)
private val Muted = Color(0xFF50655F)
private val Cream = Color(0xFFFAF9F4)
private val Border = Color(0xFFD7DED4)
private val PaleGreen = Color(0xFFE2F0E8)
private val PaleRed = Color(0xFFFAE8E5)
private val Red = Color(0xFFA33237)
private val OneLineColors = lightColorScheme(
    primary = Green,
    onPrimary = Color.White,
    surface = Cream,
    onSurface = Ink,
    onSurfaceVariant = Muted,
    outline = Border,
    outlineVariant = Border,
    error = Red,
)

@Composable
private fun OneLineScreen(
    state: PracticeState,
    connection: ConnectionStatus,
    onCheckConnection: () -> Unit,
    onSettings: () -> Unit,
    onHistory: () -> Unit,
    onHold: () -> Boolean,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
    onReplay: () -> Unit,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize().background(Cream).windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxSize().padding(horizontal = 22.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.app_name), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                TextButton(onClick = onHistory, enabled = state.phase != Phase.Recording && state.phase != Phase.Processing) {
                    Text("历史")
                }
                TextButton(
                    onClick = onSettings,
                    enabled = state.phase != Phase.Recording && state.phase != Phase.Processing,
                ) { Text("连接设置") }
            }
            HorizontalDivider(color = Border)
            ConnectionIndicator(state, connection, onCheckConnection)
            Box(Modifier.weight(1f).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                when (state.phase) {
                    Phase.Ready -> CenterMessage(
                        title = "随口说一句",
                        detail = "可以说中文，也可以说英文。",
                        modifier = Modifier.align(Alignment.Center),
                    )
                    Phase.Recording -> CenterMessage(
                        title = "正在录音",
                        detail = "${state.recordingSeconds} 秒",
                        modifier = Modifier.align(Alignment.Center),
                    )
                    Phase.Processing -> Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
                        Text(
                            when {
                                state.mode != Mode.Mac -> "正在获取英语表达…"
                                state.received -> "Mac 已收到，正在处理…"
                                else -> "正在发送到 Mac…"
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Phase.Result -> ResultPanel(state, onReplay)
                    Phase.Error -> Column(
                        Modifier.align(Alignment.Center).padding(horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            state.error.orEmpty(),
                            color = Red,
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                        )
                        if (state.canRetry) Button(onClick = onRetry) { Text("重试这一句") }
                    }
                }
            }
            RecordButton(state, onHold, onRelease, onCancel)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ConnectionIndicator(state: PracticeState, status: ConnectionStatus, onCheck: () -> Unit) {
    val (message, color) = when (status) {
        ConnectionStatus.Unconfigured -> "请选择连接方式" to Muted
        ConnectionStatus.Configured -> "已配置" to Muted
        ConnectionStatus.Checking -> "正在检测…" to Muted
        ConnectionStatus.Reachable -> (if (state.mode == Mode.Mac) "服务可达" else "连接成功") to Green
        ConnectionStatus.Unreachable -> (state.probeError ?: "连接失败") to Red
        ConnectionStatus.UnexpectedResponse -> "请核对 Mac 服务地址" to Red
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            state.mode?.let { "${it.label} · $message" } ?: message,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            color = color, style = MaterialTheme.typography.bodyMedium,
        )
        if (state.mode != null && status != ConnectionStatus.Checking) {
            TextButton(onClick = onCheck, enabled = state.phase != Phase.Recording && state.phase != Phase.Processing) {
                Text("测试连接")
            }
        }
    }
}

@Composable
private fun CenterMessage(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
}

@Composable
private fun ResultPanel(state: PracticeState, onReplay: () -> Unit) {
    val result = state.text ?: return
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("听到的原句", color = Muted, style = MaterialTheme.typography.labelLarge)
            Text(result.original, style = MaterialTheme.typography.bodyLarge)
        }
        Surface(
            color = PaleGreen,
            contentColor = Ink,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, Border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (result.isAlreadyNatural) "这句可以直接用" else "推荐说法",
                    color = Green,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    result.recommended,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onReplay) {
                Icon(painterResource(R.drawable.ic_speaker), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
                Text("重听")
            }
            if (state.isPlaying) Text("正在播放", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        state.error?.let { Text(it, color = Red, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun RecordButton(
    state: PracticeState,
    onHold: () -> Boolean,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
) {
    val hold by rememberUpdatedState(onHold)
    val release by rememberUpdatedState(onRelease)
    val cancel by rememberUpdatedState(onCancel)
    val canRecord = state.phase != Phase.Processing
    val recording = state.phase == Phase.Recording
    val label = when {
        recording -> "松开发送"
        !canRecord -> "处理中…"
        state.mode == null -> "选择连接方式"
        else -> "按住说"
    }
    val background = when {
        recording -> PaleRed
        !canRecord -> Color(0xFFE9EDE6)
        else -> Green
    }
    val foreground = when {
        recording -> Red
        !canRecord -> Muted
        else -> Color.White
    }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).background(background, RoundedCornerShape(14.dp))
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (canRecord) {
                    onClick(label = if (recording) "停止录音并发送" else "开始录音") {
                        if (recording) release() else hold()
                        true
                    }
                } else disabled()
            }
            .pointerInput(canRecord) {
                if (canRecord) {
                    detectTapGestures(onPress = {
                        if (hold()) {
                            try {
                                if (tryAwaitRelease()) release()
                            } finally {
                                cancel()
                            }
                        }
                    })
                }
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canRecord && state.mode != null) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = null, tint = foreground, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(label, color = foreground, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ConnectionDialog(model: PracticeViewModel, onClose: () -> Unit) {
    val profiles = model.profiles
    var mode by remember { mutableStateOf(profiles.selected) }
    var address by remember(mode) { mutableStateOf(profiles.address(mode)) }
    var token by remember(mode) { mutableStateOf("") }
    var error by remember(mode) { mutableStateOf<String?>(null) }
    val saved = profiles.saved(mode)
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = onClose,
        title = { Text("连接方式") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Mode.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = option == mode, role = Role.RadioButton,
                            onClick = { mode = option }).heightIn(min = 44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == mode, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(option.label, fontWeight = if (mode == option) FontWeight.Bold else FontWeight.Normal)
                    }
                }
                Text(mode.hint, style = MaterialTheme.typography.bodySmall, color = Muted)
                if (mode != Mode.Direct) {
                    OutlinedTextField(
                        value = address, modifier = Modifier.fillMaxWidth(),
                        onValueChange = { address = it; error = null },
                        label = { Text(if (mode == Mode.Mac) "Mac 服务地址" else "授权站点（HTTPS）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true,
                    )
                }
                OutlinedTextField(
                    value = token, modifier = Modifier.fillMaxWidth(),
                    onValueChange = { token = it; error = null },
                    label = { Text(if (mode == Mode.Direct) "OpenAI API Key" else "设备授权码") },
                    placeholder = { if (saved && address.trim().trimEnd('/') == profiles.address(mode)) Text("留空沿用已存凭证") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true,
                )
                if (saved) TextButton(onClick = { model.forget(mode); onClose() }) {
                    Text("清除此模式配置", color = Red)
                }
                error?.let { Text(it, color = Red) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = model.saveConnection(mode, address, token)
                if (error == null) onClose()
            }) { Text("保存并使用") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}

@Composable
private fun HistoryDialog(model: PracticeViewModel, onClose: () -> Unit) {
    var rows by remember { mutableStateOf<List<PracticeText>?>(null) }
    var message by remember { mutableStateOf("正在读取…") }
    LaunchedEffect(Unit) {
        try {
            rows = model.recent()
            message = "还没有练习记录。"
        } catch (_: android.database.SQLException) {
            message = "无法读取本机记录。"
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("本机最近 50 句") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rows.isNullOrEmpty()) Text(message)
                rows?.forEach { row ->
                    Text(row.original, color = Muted)
                    Text(row.recommended, fontWeight = FontWeight.SemiBold)
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
