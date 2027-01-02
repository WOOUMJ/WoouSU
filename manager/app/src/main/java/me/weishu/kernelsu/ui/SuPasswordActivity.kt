package me.weishu.kernelsu.ui

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Process
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.weishu.kernelsu.ui.util.SuPasswordRequest
import me.weishu.kernelsu.ui.util.authenticateWithBiometric
import me.weishu.kernelsu.ui.util.findActivity
import me.weishu.kernelsu.ui.util.loadSuPasswordRequest
import me.weishu.kernelsu.ui.util.loadSuPasswordSnapshot
import me.weishu.kernelsu.ui.util.saveSuPasswordConfig
import me.weishu.kernelsu.ui.util.verifySuPassword
import me.weishu.kernelsu.ui.util.writeSuPasswordResponse

class SuPasswordActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val nonce = intent.getStringExtra("nonce").orEmpty()
        setContent {
            MaterialTheme {
                SuPasswordPromptScreen(
                    nonce = nonce,
                    onFinish = {
                        if (!isFinishing) finish()
                    },
                )
            }
        }
    }
}

private fun resolveAppLabel(context: Context, uid: Int, processName: String): String {
    val pm = context.packageManager
    val packages = buildList {
        val processPkg = processName.substringBefore(':')
        if (processPkg.isNotBlank()) add(processPkg)
        addAll(pm.getPackagesForUid(uid).orEmpty())
    }.distinct()
    for (pkg in packages) {
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
        val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrNull()
        if (!label.isNullOrBlank()) return label
    }
    return processName.substringBefore(':').ifBlank { "UID $uid" }
}

@Composable
private fun SuPasswordPromptScreen(
    nonce: String,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var request by remember { mutableStateOf<SuPasswordRequest?>(null) }
    var appLabel by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var fingerprintAvailable by remember { mutableStateOf(false) }
    var biometricPrompting by remember { mutableStateOf(false) }
    var biometricTriggered by remember { mutableStateOf(false) }
    val signalHolder = remember { arrayOfNulls<CancellationSignal>(1) }

    DisposableEffect(Unit) {
        onDispose { signalHolder[0]?.cancel() }
    }

    suspend fun finishApproval(current: SuPasswordRequest): String? {
        val snapshot = loadSuPasswordSnapshot()
        val config = snapshot.config
        val verified = config.verifiedForBoot(snapshot.currentBootId)
        val updated = config.copy(
            enabled = true,
            managerUid = Process.myUid(),
            bootId = snapshot.currentBootId,
            verifiedUids = (verified + current.uid).distinct(),
        )
        val saved = saveSuPasswordConfig(updated)
        if (!saved.ok) {
            return "保存验证结果失败：${saved.message.ifBlank { "无法写入配置" }}"
        }
        val response = writeSuPasswordResponse(current.nonce, true)
        if (!response.ok) {
            return "返回验证结果失败：${response.message.ifBlank { "无法写入结果" }}"
        }
        return null
    }

    fun startBiometric() {
        val current = request ?: return
        val activity = context.findActivity()
        if (activity == null) {
            error = "无法启动指纹验证，请输入密码。"
            return
        }
        if (busy) return
        signalHolder[0]?.cancel()
        val signal = CancellationSignal()
        signalHolder[0] = signal
        biometricPrompting = true
        error = null
        authenticateWithBiometric(
            activity = activity,
            title = "Root 请求验证",
            subtitle = "请验证指纹以允许「$appLabel」使用 Root",
            cancellationSignal = signal,
            onSuccess = {
                biometricPrompting = false
                if (busy) return@authenticateWithBiometric
                scope.launch {
                    if (busy) return@launch
                    busy = true
                    val result = finishApproval(current)
                    busy = false
                    if (result != null) {
                        error = result
                    } else {
                        onFinish()
                    }
                }
            },
            onError = { msg ->
                biometricPrompting = false
                error = msg
            },
            onCancel = {
                biometricPrompting = false
                error = "已取消指纹验证，可输入密码继续。"
            },
        )
    }

    LaunchedEffect(Unit) {
        val loaded = runCatching { loadSuPasswordRequest() }.getOrNull()
        if (loaded == null || nonce.isEmpty() || loaded.nonce != nonce) {
            request = null
            loading = false
            return@LaunchedEffect
        }
        request = loaded
        appLabel = resolveAppLabel(context, loaded.uid, loaded.process)
        loading = false
        val snapshot = runCatching { loadSuPasswordSnapshot() }.getOrNull()
        val config = snapshot?.config
        fingerprintAvailable = config?.enabled == true && config.fingerprintAvailable
        if (fingerprintAvailable && !biometricTriggered) {
            biometricTriggered = true
            delay(300)
            startBiometric()
        }
    }

    fun deny() {
        val current = request ?: run {
            onFinish()
            return
        }
        if (busy) return
        scope.launch {
            busy = true
            runCatching { writeSuPasswordResponse(current.nonce, false) }
            busy = false
            onFinish()
        }
    }

    fun approveWithPassword() {
        val current = request ?: return
        if (busy) return
        if (password.isEmpty()) {
            error = "请输入密码。"
            return
        }
        scope.launch {
            busy = true
            error = null
            val snapshot = loadSuPasswordSnapshot()
            val config = snapshot.config
            if (!config.hasPassword) {
                error = "尚未设置密码，请先在管理器中设置。"
            } else if (!verifySuPassword(password, config)) {
                error = "密码不正确。"
                password = ""
            } else {
                val result = finishApproval(current)
                if (result != null) {
                    error = result
                } else {
                    busy = false
                    onFinish()
                    return@launch
                }
            }
            busy = false
        }
    }

    BackHandler(enabled = !busy) { deny() }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    loading -> Text(
                        text = "正在读取 Root 请求…",
                        style = MaterialTheme.typography.bodyLarge,
                    )

                    request == null -> {
                        Text(
                            text = "没有待处理的 Root 请求",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "该界面只能由 WoouSU 的 root 请求触发。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = onFinish) {
                            Text("关闭")
                        }
                    }

                    else -> {
                        val req = request!!
                        Text(
                            text = "Root 请求验证",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "应用「$appLabel」请求 root 权限",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = buildString {
                                append("UID ${req.uid} · PID ${req.pid}")
                                if (req.process.isNotBlank()) append(" · 进程 ${req.process}")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "验证通过后，该应用在本次开机期间再次申请 root 无需重复验证。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (fingerprintAvailable) {
                            OutlinedButton(
                                onClick = { startBiometric() },
                                enabled = !busy && !biometricPrompting,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (biometricPrompting) "正在等待指纹…" else "使用指纹验证")
                            }
                            Text(
                                text = "也可以输入密码验证",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedTextField(
                            value = password,
                            onValueChange = {
                                password = it
                                error = null
                            },
                            label = { Text("访问密码") },
                            singleLine = true,
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        error?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedButton(
                                onClick = { deny() },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("拒绝")
                            }
                            Button(
                                onClick = { approveWithPassword() },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("允许")
                            }
                        }
                    }
                }
            }
        }
    }
}
