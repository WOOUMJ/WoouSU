package me.weishu.kernelsu.ui.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal

fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

fun biometricErrorMessage(errorCode: Int, fallback: CharSequence?): String = when (errorCode) {
    11 -> "系统未录入指纹，请先在系统设置中添加指纹。"
    1 -> "指纹硬件暂时不可用，请使用密码验证。"
    12 -> "设备不支持指纹，请使用密码验证。"
    7, 9 -> "指纹尝试次数过多，请使用密码验证。"
    15 -> "指纹安全更新未完成，请使用密码验证。"
    else -> fallback?.toString()?.takeIf { it.isNotBlank() } ?: "指纹验证失败，请使用密码验证。"
}

fun authenticateWithBiometric(
    activity: Activity,
    title: String,
    subtitle: String,
    cancellationSignal: CancellationSignal,
    onSuccess: () -> Unit,
    onError: (String) -> Unit,
    onCancel: () -> Unit = {},
) {
    val executor = activity.mainExecutor
    val prompt = BiometricPrompt.Builder(activity)
        .setTitle(title)
        .setSubtitle(subtitle)
        .setNegativeButton("使用密码", executor) { _, _ -> onCancel() }
        .build()
    prompt.authenticate(
        cancellationSignal,
        executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                if (errorCode == 5 || errorCode == 10 || errorCode == 13) {
                    onCancel()
                } else {
                    onError(biometricErrorMessage(errorCode, errString))
                }
            }

            override fun onAuthenticationFailed() {
                onError("未识别到指纹，请重试或使用密码验证。")
            }
        },
    )
}
