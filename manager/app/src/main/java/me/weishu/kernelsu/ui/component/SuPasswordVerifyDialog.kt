package me.weishu.kernelsu.ui.component

import android.os.CancellationSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.weishu.kernelsu.ui.util.SuPasswordSnapshot
import me.weishu.kernelsu.ui.util.authenticateWithBiometric
import me.weishu.kernelsu.ui.util.findActivity
import me.weishu.kernelsu.ui.util.loadSuPasswordSnapshot
import me.weishu.kernelsu.ui.util.verifySuPassword

@Composable
fun SuPasswordVerifyDialog(
    title: String,
    message: String? = null,
    snapshot: SuPasswordSnapshot,
    allowFingerprint: Boolean = true,
    onDismiss: () -> Unit,
    onVerified: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var biometricPrompting by remember { mutableStateOf(false) }
    var biometricTriggered by remember { mutableStateOf(false) }
    val signalHolder = remember { arrayOfNulls<CancellationSignal>(1) }
    val fingerprintAvailable =
        allowFingerprint && snapshot.config.fingerprintEnabled && snapshot.config.fingerprintBound

    DisposableEffect(Unit) {
        onDispose { signalHolder[0]?.cancel() }
    }

    fun cancelBiometric() {
        signalHolder[0]?.cancel()
        signalHolder[0] = null
        biometricPrompting = false
    }

    fun startBiometric() {
        val act = activity
        if (act == null) {
            error = "无法启动指纹验证，请使用密码。"
            return
        }
        cancelBiometric()
        val signal = CancellationSignal()
        signalHolder[0] = signal
        biometricPrompting = true
        error = null
        authenticateWithBiometric(
            activity = act,
            title = title,
            subtitle = "请验证指纹以继续",
            cancellationSignal = signal,
            onSuccess = {
                biometricPrompting = false
                onVerified()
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

    fun submit() {
        if (busy) return
        if (password.isEmpty()) {
            error = "请输入密码。"
            return
        }
        scope.launch {
            busy = true
            error = null
            val ok = verifySuPassword(password, snapshot.config)
            busy = false
            if (ok) {
                onVerified()
            } else {
                error = "密码不正确。"
                password = ""
            }
        }
    }

    LaunchedEffect(fingerprintAvailable, activity) {
        if (fingerprintAvailable && !biometricTriggered && activity != null) {
            biometricTriggered = true
            delay(250)
            startBiometric()
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!busy) {
                cancelBiometric()
                onDismiss()
            }
        },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                message?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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
                    label = { Text("密码") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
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
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = !busy) {
                Text("验证")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    cancelBiometric()
                    onDismiss()
                },
                enabled = !busy,
            ) {
                Text("取消")
            }
        },
    )
}

internal data class GuardRequest(
    val title: String,
    val message: String?,
    val snapshot: SuPasswordSnapshot,
    val allowFingerprint: Boolean,
    val onVerified: () -> Unit,
    val onDismiss: (() -> Unit)?,
)

class SuPasswordGuard internal constructor(
    private val scope: CoroutineScope,
    private val show: (GuardRequest) -> Unit,
) {
    fun run(
        title: String,
        message: String? = null,
        allowFingerprint: Boolean = true,
        onDismiss: (() -> Unit)? = null,
        onVerified: () -> Unit,
    ) {
        scope.launch {
            val snapshot = runCatching { loadSuPasswordSnapshot() }.getOrNull()
            if (snapshot == null || !snapshot.config.enabled || !snapshot.config.hasPassword) {
                onVerified()
            } else {
                show(GuardRequest(title, message, snapshot, allowFingerprint, onVerified, onDismiss))
            }
        }
    }
}

@Composable
fun rememberSuPasswordGuard(): SuPasswordGuard {
    val scope = rememberCoroutineScope()
    var request by remember { mutableStateOf<GuardRequest?>(null) }
    request?.let { req ->
        SuPasswordVerifyDialog(
            title = req.title,
            message = req.message,
            snapshot = req.snapshot,
            allowFingerprint = req.allowFingerprint,
            onDismiss = {
                request = null
                req.onDismiss?.invoke()
            },
            onVerified = {
                request = null
                req.onVerified()
            },
        )
    }
    return SuPasswordGuard(scope) { req -> request = req }
}
