package me.weishu.kernelsu.ui.screen.password

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import me.weishu.kernelsu.ui.LocalUiMode
import me.weishu.kernelsu.ui.UiMode
import me.weishu.kernelsu.ui.component.material.ExpressiveScaffold
import me.weishu.kernelsu.ui.component.material.SegmentedColumn
import me.weishu.kernelsu.ui.component.material.SegmentedListItem
import me.weishu.kernelsu.ui.component.material.SegmentedSwitchItem
import me.weishu.kernelsu.ui.component.material.TopBarBackButton
import me.weishu.kernelsu.ui.component.material.expressiveTopAppBarColors
import me.weishu.kernelsu.ui.component.miuix.ManagerSwitchPreference
import me.weishu.kernelsu.ui.component.miuix.managerCardColors
import me.weishu.kernelsu.ui.component.miuix.managerScreenBarColor
import me.weishu.kernelsu.ui.component.miuix.managerScreenContainerColor
import me.weishu.kernelsu.ui.component.rememberSuPasswordGuard
import me.weishu.kernelsu.ui.navigation3.LocalNavigator
import me.weishu.kernelsu.ui.util.SU_PASSWORD_MIN_LENGTH
import me.weishu.kernelsu.ui.util.SuPasswordConfig
import me.weishu.kernelsu.ui.util.SuPasswordSnapshot
import me.weishu.kernelsu.ui.util.authenticateWithBiometric
import me.weishu.kernelsu.ui.util.clearSuPasswordUidVerified
import me.weishu.kernelsu.ui.util.findActivity
import me.weishu.kernelsu.ui.util.loadSuPasswordSnapshot
import me.weishu.kernelsu.ui.util.saveSuPasswordConfig
import me.weishu.kernelsu.ui.util.verifySuPassword
import me.weishu.kernelsu.ui.util.withNewPassword
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

private const val TITLE = "密码验证"

private const val HINT = "启用后，其他应用请求 root 时按应用逐个验证；某应用通过验证后，在本次开机期间持续有效，" +
    "重启后需要重新验证。关闭密码验证、修改密码、管理指纹、撤销已验证应用，以及在管理器中授权/取消授权 root、" +
    "安装/启停/删除模块、动态管理器签名时，都需要输入密码验证。管理器自身与 ADB shell 不受密码验证影响。"

private const val FORGOT_HINT = "提示：密码与验证配置保存在系统隐藏配置区，清除管理器数据不会使其失效；" +
    "忘记密码需通过恢复出厂设置重置。"

private enum class PwDialogKind { SET, CHANGE }

private data class PasswordUiState(
    val loading: Boolean = true,
    val snapshot: SuPasswordSnapshot? = null,
    val busy: Boolean = false,
    val dialog: PwDialogKind? = null,
    val message: String? = null,
)

private data class VerifiedAppInfo(
    val uid: Int,
    val label: String,
    val packageName: String?,
)

private class PasswordController(
    val state: PasswordUiState,
    val openDialog: (PwDialogKind) -> Unit,
    val dismissDialog: () -> Unit,
    val dismissMessage: () -> Unit,
    val requestSetEnabled: (Boolean) -> Unit,
    val requestAddFingerprint: () -> Unit,
    val requestToggleFingerprint: (Boolean) -> Unit,
    val requestDeleteFingerprint: () -> Unit,
    val requestRevokeVerified: (Int) -> Unit,
    val submitSetPassword: (String, String) -> Unit,
    val submitChangePassword: (String, String, String) -> Unit,
)

@Composable
private fun rememberPasswordController(guard: me.weishu.kernelsu.ui.component.SuPasswordGuard): PasswordController {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var snapshot by remember { mutableStateOf<SuPasswordSnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<PwDialogKind?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val biometricSignal = remember { arrayOfNulls<CancellationSignal>(1) }

    DisposableEffect(Unit) {
        onDispose { biometricSignal[0]?.cancel() }
    }

    suspend fun reload() {
        snapshot = loadSuPasswordSnapshot()
    }

    fun launchAction(action: suspend () -> String?) {
        if (busy) return
        scope.launch {
            busy = true
            message = action()
            runCatching { reload() }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        runCatching { reload() }
        loading = false
    }

    val config = snapshot?.config ?: SuPasswordConfig()

    fun launchBiometricAdd() {
        val activity = context.findActivity()
        if (activity == null) {
            message = "无法启动指纹验证。"
            return
        }
        biometricSignal[0]?.cancel()
        val signal = CancellationSignal()
        biometricSignal[0] = signal
        authenticateWithBiometric(
            activity = activity,
            title = "添加指纹",
            subtitle = "请验证系统指纹以绑定快捷验证",
            cancellationSignal = signal,
            onSuccess = {
                launchAction {
                    val result = saveSuPasswordConfig(
                        config.copy(fingerprintBound = true, fingerprintEnabled = true)
                    )
                    if (result.ok) {
                        "指纹已添加并启用快捷验证。"
                    } else {
                        "保存失败：${result.message.ifBlank { "无法写入配置" }}"
                    }
                }
            },
            onError = { message = it },
            onCancel = { message = "已取消添加指纹。" },
        )
    }

    return PasswordController(
        state = PasswordUiState(
            loading = loading,
            snapshot = snapshot,
            busy = busy,
            dialog = dialog,
            message = message,
        ),
        openDialog = { dialog = it },
        dismissDialog = { dialog = null },
        dismissMessage = { message = null },
        requestSetEnabled = { enabled ->
            if (!busy) {
                if (enabled && !config.hasPassword) {
                    dialog = PwDialogKind.SET
                } else {
                    val title = if (enabled) "启用密码验证" else "关闭密码验证"
                    val action = {
                        launchAction {
                            val result = saveSuPasswordConfig(
                                config.copy(
                                    enabled = enabled,
                                    verifiedUids = emptyList(),
                                    bootId = "",
                                )
                            )
                            if (result.ok) {
                                if (enabled) "已启用密码验证。" else "已关闭密码验证。"
                            } else {
                                "操作失败：${result.message.ifBlank { "无法写入配置" }}"
                            }
                        }
                    }
                    guard.run(
                        title = title,
                        message = "此操作需要输入密码验证。",
                        allowFingerprint = false,
                        onVerified = action,
                    )
                }
            }
        },
        requestAddFingerprint = {
            if (!busy) {
                guard.run(
                    title = "添加指纹",
                    message = "添加指纹前需要输入密码验证。",
                    allowFingerprint = false,
                    onVerified = { launchBiometricAdd() },
                )
            }
        },
        requestToggleFingerprint = { enabled ->
            if (!busy) {
                val action = {
                    launchAction {
                        val result = saveSuPasswordConfig(config.copy(fingerprintEnabled = enabled))
                        if (result.ok) {
                            if (enabled) "已启用指纹快捷验证。" else "已关闭指纹快捷验证。"
                        } else {
                            "操作失败：${result.message.ifBlank { "无法写入配置" }}"
                        }
                    }
                }
                guard.run(
                    title = if (enabled) "启用指纹快捷验证" else "关闭指纹快捷验证",
                    message = "此操作需要输入密码验证。",
                    allowFingerprint = false,
                    onVerified = action,
                )
            }
        },
        requestDeleteFingerprint = {
            if (!busy) {
                guard.run(
                    title = "删除指纹",
                    message = "删除指纹绑定需要输入密码验证。",
                    allowFingerprint = false,
                    onVerified = {
                        launchAction {
                            val result = saveSuPasswordConfig(
                                config.copy(fingerprintBound = false, fingerprintEnabled = false)
                            )
                            if (result.ok) "已删除指纹绑定。" else "操作失败：${result.message}"
                        }
                    },
                )
            }
        },
        requestRevokeVerified = { uid ->
            if (!busy) {
                guard.run(
                    title = "撤销应用验证",
                    message = "撤销后，该应用下次请求 root 时需要重新验证。",
                    onVerified = {
                        launchAction {
                            val result = clearSuPasswordUidVerified(uid)
                            when {
                                result == null -> "该应用已不在已验证列表中。"
                                result.ok -> "已撤销该应用在本次开机的验证。"
                                else -> "撤销失败：${result.message.ifBlank { "无法写入配置" }}"
                            }
                        }
                    },
                )
            }
        },
        submitSetPassword = { newPassword, confirmPassword ->
            dialog = null
            if (newPassword != confirmPassword) {
                message = "两次输入的密码不一致。"
            } else if (newPassword.length < SU_PASSWORD_MIN_LENGTH) {
                message = "密码至少需要 $SU_PASSWORD_MIN_LENGTH 个字符。"
            } else {
                launchAction {
                    val updated = withNewPassword(newPassword, config)
                    if (updated == null) {
                        "密码设置失败。"
                    } else {
                        val result = saveSuPasswordConfig(updated)
                        if (result.ok) {
                            "密码已设置并启用密码验证。"
                        } else {
                            "保存失败：${result.message.ifBlank { "无法写入配置" }}"
                        }
                    }
                }
            }
        },
        submitChangePassword = { currentPassword, newPassword, confirmPassword ->
            dialog = null
            if (newPassword != confirmPassword) {
                message = "两次输入的新密码不一致。"
            } else if (newPassword.length < SU_PASSWORD_MIN_LENGTH) {
                message = "密码至少需要 $SU_PASSWORD_MIN_LENGTH 个字符。"
            } else {
                launchAction {
                    if (!verifySuPassword(currentPassword, config)) {
                        "当前密码不正确。"
                    } else {
                        val updated = withNewPassword(newPassword, config)
                        if (updated == null) {
                            "密码修改失败。"
                        } else {
                            val savedConfig = updated.copy(
                                enabled = config.enabled,
                                fingerprintEnabled = config.fingerprintEnabled,
                                fingerprintBound = config.fingerprintBound,
                            )
                            val result = saveSuPasswordConfig(savedConfig)
                            if (result.ok) {
                                "密码已修改，已清除本次开机的应用验证记录。"
                            } else {
                                "保存失败：${result.message.ifBlank { "无法写入配置" }}"
                            }
                        }
                    }
                }
            }
        },
    )
}

private fun statusText(state: PasswordUiState, verifiedCount: Int): String = when {
    state.loading -> "正在读取配置…"
    state.snapshot?.config?.enabled != true -> "密码验证未启用"
    else -> "密码验证已启用 · 本次开机已有 $verifiedCount 个应用通过验证"
}

private fun resolveVerifiedApps(context: Context, uids: List<Int>): List<VerifiedAppInfo> {
    val pm = context.packageManager
    return uids.distinct().map { uid ->
        val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull()?.toList().orEmpty()
        var label = ""
        var packageName: String? = packages.firstOrNull()
        for (pkg in packages) {
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
            val resolved = runCatching { pm.getApplicationLabel(info).toString() }.getOrNull().orEmpty()
            if (resolved.isNotBlank()) {
                label = resolved
                packageName = pkg
                break
            }
        }
        VerifiedAppInfo(
            uid = uid,
            label = label.ifBlank { "UID $uid" },
            packageName = packageName,
        )
    }
}

@Composable
private fun rememberVerifiedApps(state: PasswordUiState): List<VerifiedAppInfo> {
    val context = LocalContext.current
    val snapshot = state.snapshot
    val uids = remember(snapshot) {
        snapshot?.config?.verifiedForBoot(snapshot.currentBootId).orEmpty()
    }
    return remember(context, uids) {
        resolveVerifiedApps(context, uids)
    }
}

@Composable
fun PasswordProtectionScreen() {
    val navigator = LocalNavigator.current
    val guard = rememberSuPasswordGuard()
    val controller = rememberPasswordController(guard)
    val state = controller.state

    when (state.dialog) {
        PwDialogKind.SET -> PasswordInputDialog(
            title = "设置密码",
            needCurrent = false,
            confirmLabel = "设置并启用",
            busy = state.busy,
            onDismiss = controller.dismissDialog,
            onSubmit = { _, newPassword, confirmPassword ->
                controller.submitSetPassword(newPassword, confirmPassword)
            },
        )

        PwDialogKind.CHANGE -> PasswordInputDialog(
            title = "修改密码",
            needCurrent = true,
            confirmLabel = "修改密码",
            busy = state.busy,
            onDismiss = controller.dismissDialog,
            onSubmit = controller.submitChangePassword,
        )

        null -> Unit
    }

    state.message?.let { text ->
        AlertDialog(
            onDismissRequest = controller.dismissMessage,
            confirmButton = {
                TextButton(onClick = controller.dismissMessage) { Text("确定") }
            },
            text = { Text(text) },
        )
    }

    when (LocalUiMode.current) {
        UiMode.Miuix -> PasswordProtectionScreenMiuix(controller, onBack = { navigator.pop() })
        UiMode.Material -> PasswordProtectionScreenMaterial(controller, onBack = { navigator.pop() })
    }
}

@Composable
private fun PasswordInputDialog(
    title: String,
    needCurrent: Boolean,
    confirmLabel: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String, String, String) -> Unit,
) {
    var current by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (needCurrent) {
                    OutlinedTextField(
                        value = current,
                        onValueChange = {
                            current = it
                            error = null
                        },
                        label = { Text("当前密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = newPassword,
                    onValueChange = {
                        newPassword = it
                        error = null
                    },
                    label = { Text("新密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it
                        error = null
                    },
                    label = { Text("确认新密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "至少 $SU_PASSWORD_MIN_LENGTH 个字符。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            TextButton(
                enabled = !busy,
                onClick = {
                    when {
                        needCurrent && current.isEmpty() -> error = "请输入当前密码。"
                        newPassword.length < SU_PASSWORD_MIN_LENGTH ->
                            error = "密码至少需要 $SU_PASSWORD_MIN_LENGTH 个字符。"

                        newPassword != confirmPassword -> error = "两次输入的密码不一致。"
                        else -> onSubmit(current, newPassword, confirmPassword)
                    }
                },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun PasswordProtectionScreenMaterial(controller: PasswordController, onBack: () -> Unit) {
    val state = controller.state
    val config = state.snapshot?.config ?: SuPasswordConfig()
    val verifiedApps = rememberVerifiedApps(state)
    val busy = state.busy
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    ExpressiveScaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(TITLE) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
                colors = expressiveTopAppBarColors(),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp),
        ) {
            Text(
                text = HINT,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
            Text(
                text = statusText(state, verifiedApps.size),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
            )

            SegmentedColumn(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = listOf(
                    {
                        SegmentedSwitchItem(
                            icon = Icons.Filled.Lock,
                            title = "启用密码验证",
                            summary = "关闭时需要输入密码验证",
                            checked = config.enabled,
                            enabled = !busy && !state.loading,
                            onCheckedChange = controller.requestSetEnabled,
                        )
                    },
                    {
                        SegmentedListItem(
                            onClick = {
                                if (!busy) {
                                    controller.openDialog(
                                        if (config.hasPassword) PwDialogKind.CHANGE else PwDialogKind.SET
                                    )
                                }
                            },
                            enabled = !busy,
                            headlineContent = { Text(if (config.hasPassword) "修改密码" else "设置密码") },
                            supportingContent = {
                                Text(
                                    if (config.hasPassword) {
                                        "修改后已通过验证的应用需重新验证"
                                    } else {
                                        "设置后即可开启密码验证"
                                    }
                                )
                            },
                            leadingContent = { Icon(Icons.Filled.Security, null) },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        )
                    },
                ),
            )

            SegmentedColumn(
                title = "指纹快捷验证",
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = buildList {
                    if (!config.enabled || !config.hasPassword) {
                        add {
                            SegmentedListItem(
                                enabled = false,
                                headlineContent = { Text("请先设置密码并启用密码验证") },
                                supportingContent = { Text("启用后才能添加指纹快捷验证") },
                                leadingContent = { Icon(Icons.Filled.Fingerprint, null) },
                            )
                        }
                    } else if (config.fingerprintBound) {
                        add {
                            SegmentedSwitchItem(
                                icon = Icons.Filled.Fingerprint,
                                title = "启用指纹快捷验证",
                                summary = "验证时可使用指纹代替输入密码",
                                checked = config.fingerprintEnabled,
                                enabled = !busy,
                                onCheckedChange = controller.requestToggleFingerprint,
                            )
                        }
                        add {
                            SegmentedListItem(
                                onClick = controller.requestDeleteFingerprint,
                                enabled = !busy,
                                headlineContent = { Text("删除指纹") },
                                supportingContent = { Text("删除仅解除本应用的指纹绑定，需输入密码验证") },
                                leadingContent = { Icon(Icons.Filled.Delete, null) },
                                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            )
                        }
                    } else {
                        add {
                            SegmentedListItem(
                                onClick = controller.requestAddFingerprint,
                                enabled = !busy,
                                headlineContent = { Text("添加指纹") },
                                supportingContent = { Text("添加时先输入密码验证，再验证系统指纹完成绑定") },
                                leadingContent = { Icon(Icons.Filled.Fingerprint, null) },
                                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            )
                        }
                    }
                },
            )

            SegmentedColumn(
                title = "已验证应用",
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 13.dp),
                content = buildList {
                    if (verifiedApps.isEmpty()) {
                        add {
                            SegmentedListItem(
                                enabled = false,
                                headlineContent = { Text("暂无已验证应用") },
                                supportingContent = {
                                    Text(
                                        if (!config.enabled) {
                                            "密码验证未启用"
                                        } else {
                                            "应用通过验证后会显示在这里，可随时撤销"
                                        }
                                    )
                                },
                                leadingContent = { Icon(Icons.Filled.VerifiedUser, null) },
                            )
                        }
                    } else {
                        verifiedApps.forEach { app ->
                            add {
                                SegmentedListItem(
                                    headlineContent = { Text(app.label) },
                                    supportingContent = {
                                        Text(
                                            listOfNotNull(app.packageName, "UID ${app.uid}")
                                                .joinToString(" · ")
                                        )
                                    },
                                    leadingContent = { Icon(Icons.Filled.VerifiedUser, null) },
                                    trailingContent = {
                                        TextButton(
                                            onClick = { controller.requestRevokeVerified(app.uid) },
                                            enabled = !busy,
                                        ) {
                                            Text("撤销")
                                        }
                                    },
                                )
                            }
                        }
                    }
                },
            )

            Text(
                text = FORGOT_HINT,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun PasswordProtectionScreenMiuix(controller: PasswordController, onBack: () -> Unit) {
    val state = controller.state
    val config = state.snapshot?.config ?: SuPasswordConfig()
    val verifiedApps = rememberVerifiedApps(state)
    val busy = state.busy
    val scrollBehavior = MiuixScrollBehavior()

    Scaffold(
        containerColor = managerScreenContainerColor(),
        topBar = {
            SmallTopAppBar(
                title = TITLE,
                color = managerScreenBarColor(false),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MiuixIcon(
                            imageVector = MiuixIcons.Back,
                            contentDescription = null,
                            tint = colorScheme.onBackground,
                        )
                    }
                },
            )
        },
        popupHost = { },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 40.dp),
        ) {
            Card(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth(),
                colors = managerCardColors(colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    MiuixText(
                        text = HINT,
                        fontSize = 13.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                    MiuixText(
                        text = statusText(state, verifiedApps.size),
                        fontSize = 12.sp,
                        color = colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            Card(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth(),
                colors = managerCardColors(colorScheme.surfaceContainer),
            ) {
                ManagerSwitchPreference(
                    title = "启用密码验证",
                    summary = "关闭时需要输入密码验证",
                    startAction = {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                            tint = colorScheme.onBackground,
                        )
                    },
                    checked = config.enabled,
                    enabled = !busy && !state.loading,
                    onCheckedChange = controller.requestSetEnabled,
                )
                ArrowPreference(
                    title = if (config.hasPassword) "修改密码" else "设置密码",
                    summary = if (config.hasPassword) {
                        "修改后已通过验证的应用需重新验证"
                    } else {
                        "设置后即可开启密码验证"
                    },
                    startAction = {
                        Icon(
                            Icons.Filled.Security,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                            tint = colorScheme.onBackground,
                        )
                    },
                    onClick = {
                        if (!busy) {
                            controller.openDialog(
                                if (config.hasPassword) PwDialogKind.CHANGE else PwDialogKind.SET
                            )
                        }
                    },
                )
            }

            MiuixText(
                text = "指纹快捷验证",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 18.dp).padding(bottom = 8.dp),
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = managerCardColors(colorScheme.surfaceContainer),
            ) {
                when {
                    !config.enabled || !config.hasPassword -> MiuixText(
                        text = "请先设置密码并启用密码验证，再添加指纹。",
                        fontSize = 12.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(14.dp),
                    )

                    config.fingerprintBound -> {
                        ManagerSwitchPreference(
                            title = "启用指纹快捷验证",
                            summary = "验证时可使用指纹代替输入密码",
                            startAction = {
                                Icon(
                                    Icons.Filled.Fingerprint,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                    tint = colorScheme.onBackground,
                                )
                            },
                            checked = config.fingerprintEnabled,
                            enabled = !busy,
                            onCheckedChange = controller.requestToggleFingerprint,
                        )
                        ArrowPreference(
                            title = "删除指纹",
                            summary = "删除仅解除本应用的指纹绑定，需输入密码验证",
                            startAction = {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                    tint = colorScheme.onBackground,
                                )
                            },
                            onClick = controller.requestDeleteFingerprint,
                        )
                    }

                    else -> ArrowPreference(
                        title = "添加指纹",
                        summary = "添加时先输入密码验证，再验证系统指纹完成绑定",
                        startAction = {
                            Icon(
                                Icons.Filled.Fingerprint,
                                contentDescription = null,
                                modifier = Modifier.padding(end = 6.dp),
                                tint = colorScheme.onBackground,
                            )
                        },
                        onClick = controller.requestAddFingerprint,
                    )
                }
            }

            MiuixText(
                text = "已验证应用",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 18.dp).padding(bottom = 8.dp),
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = managerCardColors(colorScheme.surfaceContainer),
            ) {
                Column {
                    if (verifiedApps.isEmpty()) {
                        MiuixText(
                            text = if (!config.enabled) {
                                "密码验证未启用"
                            } else {
                                "暂无已验证应用；应用通过验证后会显示在这里。"
                            },
                            fontSize = 12.sp,
                            color = colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(14.dp),
                        )
                    } else {
                        verifiedApps.forEach { app ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    MiuixText(
                                        text = app.label,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    MiuixText(
                                        text = listOfNotNull(app.packageName, "UID ${app.uid}")
                                            .joinToString(" · "),
                                        fontSize = 12.sp,
                                        color = colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                TextButton(
                                    onClick = { controller.requestRevokeVerified(app.uid) },
                                    enabled = !busy,
                                ) {
                                    Text("撤销")
                                }
                            }
                        }
                    }
                }
            }

            MiuixText(
                text = FORGOT_HINT,
                fontSize = 11.sp,
                color = colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}
