package cn.rok.oneline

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
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    if (!it) model.reportPermissionDenied()
                }

                OneLineScreen(
                    state = state,
                    connection = connection,
                    onCheckConnection = model::refreshConnection,
                    onSettings = { showSettings = true },
                    onHold = {
                        when {
                            state.serverAddress.isEmpty() -> {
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

                if (showSettings) {
                    ConnectionDialog(
                        address = state.serverAddress,
                        deviceToken = model.deviceToken,
                        onClose = { showSettings = false },
                        onSave = { address, token ->
                            val saved = model.saveConnection(address, token)
                            if (saved) showSettings = false
                            saved
                        },
                    )
                }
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
                Text("OneLine", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                TextButton(
                    onClick = onSettings,
                    enabled = state.phase != Phase.Recording && state.phase != Phase.Processing,
                ) { Text("连接设置") }
            }
            HorizontalDivider(color = Border)
            ConnectionIndicator(connection, onCheckConnection)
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
                            if (state.received) "已收到，正在处理…" else "正在发送录音…",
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
private fun ConnectionIndicator(status: ConnectionStatus, onCheck: () -> Unit) {
    val (message, color) = when (status) {
        ConnectionStatus.Unconfigured -> "请先设置服务地址" to Muted
        ConnectionStatus.Checking -> "正在检测服务器…" to Muted
        ConnectionStatus.Reachable -> "OneLine 服务器可达" to Green
        ConnectionStatus.Unreachable -> "连不上服务器" to Red
        ConnectionStatus.UnexpectedResponse -> "服务响应异常，请核对 OneLine 地址和 Mac 服务。" to Red
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            color = color,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (status == ConnectionStatus.Unreachable || status == ConnectionStatus.UnexpectedResponse) {
            TextButton(onClick = onCheck) { Text("重新检测") }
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
        state.serverAddress.isEmpty() -> "设置 Mac 地址"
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
        if (canRecord && state.serverAddress.isNotEmpty()) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = null, tint = foreground, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(label, color = foreground, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ConnectionDialog(
    address: String,
    deviceToken: String,
    onClose: () -> Unit,
    onSave: (String, String) -> Boolean,
) {
    var typed by remember { mutableStateOf(address) }
    var token by remember { mutableStateOf(deviceToken) }
    var badAddress by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("连接设置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it; badAddress = false },
                    label = { Text("服务地址") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it; badAddress = false },
                    label = { Text("设备令牌") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
                if (badAddress) Text("请检查服务地址和设备令牌。", color = Red)
            }
        },
        confirmButton = { TextButton(onClick = { badAddress = !onSave(typed, token) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
