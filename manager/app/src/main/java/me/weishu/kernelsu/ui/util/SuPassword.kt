package me.weishu.kernelsu.ui.util

import android.os.Process
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private const val SU_PASSWORD_CONFIG_PATH = "/data/adb/ksu/.su_password.json"
private const val SU_PASSWORD_BACKUP_PATH = "/data/adb/ksu/.su_password.bak"
private const val SU_PASSWORD_LEGACY_PATH = "/data/adb/ksu/su_password.json"
private const val SU_PASSWORD_REQUEST_PATH = "/data/adb/ksu/su_pw_request.json"
private const val SU_PASSWORD_RESPONSE_PATH = "/data/adb/ksu/su_pw_response.json"
private const val PBKDF2_ITERATIONS = 120_000
const val SU_PASSWORD_MIN_LENGTH = 4
private const val PASSWORD_OUTPUT_BITS = 256
private const val PASSWORD_SALT_BYTES = 16
private const val SNAPSHOT_MARKER = "__WSU_PW__"
private const val FILE_MARKER = "__WSU_FILE__"

data class SuPasswordConfig(
    val enabled: Boolean = false,
    val managerUid: Int = 0,
    val salt: String = "",
    val passwordHash: String = "",
    val bootId: String = "",
    val verifiedUids: List<Int> = emptyList(),
    val fingerprintEnabled: Boolean = false,
    val fingerprintBound: Boolean = false,
) {
    val hasPassword: Boolean get() = salt.isNotEmpty() && passwordHash.isNotEmpty()
    val fingerprintAvailable: Boolean
        get() = fingerprintEnabled && fingerprintBound

    fun verifiedForBoot(currentBootId: String): List<Int> =
        if (bootId.isNotEmpty() && bootId == currentBootId) verifiedUids else emptyList()

    fun isVerified(uid: Int, currentBootId: String): Boolean =
        enabled && hasPassword && verifiedForBoot(currentBootId).contains(uid)
}

data class SuPasswordSnapshot(
    val config: SuPasswordConfig,
    val currentBootId: String,
)

data class SuPasswordRequest(
    val nonce: String,
    val uid: Int,
    val pid: Int,
    val time: Long,
    val process: String,
)

private fun encodeBase64(bytes: ByteArray): String =
    Base64.encodeToString(bytes, Base64.NO_WRAP)

private fun decodeBase64(text: String): ByteArray? =
    runCatching { Base64.decode(text, Base64.NO_WRAP) }.getOrNull()

private fun derivePasswordHash(password: String, salt: ByteArray): ByteArray {
    val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, PASSWORD_OUTPUT_BITS)
    return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(spec)
        .encoded
}

private suspend fun execRoot(command: String): ExecResult = withContext(Dispatchers.IO) {
    withNewRootShell {
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        val result = newJob()
            .add(command)
            .to(out, err)
            .exec()
        val detail = (out + err).map { it.trim() }.filter { it.isNotEmpty() }
        ExecResult(result.isSuccess, detail.joinToString("\n"))
    }
}

private fun parseSuPasswordConfigOrNull(raw: String): SuPasswordConfig? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        val obj = JSONObject(trimmed)
        val verifiedUids = buildList {
            val array = obj.optJSONArray("verified_uids") ?: JSONArray()
            for (i in 0 until array.length()) {
                val uid = array.optInt(i, -1)
                if (uid > 0) add(uid)
            }
        }
        SuPasswordConfig(
            enabled = obj.optBoolean("enabled", false),
            managerUid = obj.optInt("manager_uid", 0),
            salt = obj.optString("salt", ""),
            passwordHash = obj.optString("password_hash", ""),
            bootId = obj.optString("boot_id", ""),
            verifiedUids = verifiedUids,
            fingerprintEnabled = obj.optBoolean("fingerprint_enabled", false),
            fingerprintBound = obj.optBoolean("fingerprint_bound", false),
        )
    }.getOrNull()
}

suspend fun loadSuPasswordSnapshot(): SuPasswordSnapshot = withContext(Dispatchers.IO) {
    val result = execRoot(
        "cat /proc/sys/kernel/random/boot_id 2>/dev/null; echo '$SNAPSHOT_MARKER'; " +
            "for f in $SU_PASSWORD_CONFIG_PATH $SU_PASSWORD_BACKUP_PATH $SU_PASSWORD_LEGACY_PATH; do " +
            "echo '$FILE_MARKER'; cat \"\$f\" 2>/dev/null || true; done; " +
            "if [ -s $SU_PASSWORD_LEGACY_PATH ]; then " +
            "if [ ! -s $SU_PASSWORD_CONFIG_PATH ] && [ ! -s $SU_PASSWORD_BACKUP_PATH ]; then " +
            "cp $SU_PASSWORD_LEGACY_PATH $SU_PASSWORD_CONFIG_PATH && " +
            "cp $SU_PASSWORD_LEGACY_PATH $SU_PASSWORD_BACKUP_PATH && " +
            "chmod 600 $SU_PASSWORD_CONFIG_PATH $SU_PASSWORD_BACKUP_PATH; fi; " +
            "if [ -s $SU_PASSWORD_CONFIG_PATH ] || [ -s $SU_PASSWORD_BACKUP_PATH ]; then " +
            "rm -f $SU_PASSWORD_LEGACY_PATH; fi; fi"
    )
    val parts = result.message.split(SNAPSHOT_MARKER, limit = 2)
    val currentBootId = parts.getOrNull(0)?.trim().orEmpty()
    val configs = parts.getOrNull(1).orEmpty()
        .split(FILE_MARKER)
        .mapNotNull { parseSuPasswordConfigOrNull(it) }
    val config = configs.firstOrNull { it.enabled && it.hasPassword }
        ?: configs.firstOrNull()
        ?: SuPasswordConfig()
    SuPasswordSnapshot(
        config = config,
        currentBootId = currentBootId,
    )
}

suspend fun saveSuPasswordConfig(config: SuPasswordConfig): ExecResult = withContext(Dispatchers.IO) {
    val verifiedArray = JSONArray()
    config.verifiedUids.distinct().forEach { verifiedArray.put(it) }
    val json = JSONObject().apply {
        put("enabled", config.enabled)
        put("manager_uid", Process.myUid())
        put("salt", config.salt)
        put("password_hash", config.passwordHash)
        put("boot_id", config.bootId)
        put("verified_uids", verifiedArray)
        put("fingerprint_enabled", config.fingerprintEnabled)
        put("fingerprint_bound", config.fingerprintBound)
    }.toString()
    val encoded = encodeBase64(json.toByteArray(Charsets.UTF_8))
    execRoot(
        "mkdir -p /data/adb/ksu && " +
            "printf '%s' '$encoded' | base64 -d > $SU_PASSWORD_CONFIG_PATH && " +
            "chmod 600 $SU_PASSWORD_CONFIG_PATH && chown root:root $SU_PASSWORD_CONFIG_PATH && " +
            "printf '%s' '$encoded' | base64 -d > $SU_PASSWORD_BACKUP_PATH && " +
            "chmod 600 $SU_PASSWORD_BACKUP_PATH && chown root:root $SU_PASSWORD_BACKUP_PATH && " +
            "rm -f $SU_PASSWORD_LEGACY_PATH"
    )
}

suspend fun verifySuPassword(password: String, config: SuPasswordConfig): Boolean =
    withContext(Dispatchers.Default) {
        if (!config.hasPassword || password.isEmpty()) return@withContext false
        val salt = decodeBase64(config.salt) ?: return@withContext false
        val expected = decodeBase64(config.passwordHash) ?: return@withContext false
        val actual = derivePasswordHash(password, salt)
        MessageDigest.isEqual(actual, expected)
    }

suspend fun loadSuPasswordRequest(): SuPasswordRequest? = withContext(Dispatchers.IO) {
    val result = execRoot("cat $SU_PASSWORD_REQUEST_PATH 2>/dev/null || true")
    if (result.message.isBlank()) return@withContext null
    runCatching {
        val obj = JSONObject(result.message.trim())
        SuPasswordRequest(
            nonce = obj.optString("nonce", ""),
            uid = obj.optInt("uid", -1),
            pid = obj.optInt("pid", -1),
            time = obj.optLong("time", 0L),
            process = obj.optString("process", ""),
        )
    }.getOrNull()?.takeIf { it.nonce.isNotEmpty() && it.uid >= 0 }
}

suspend fun writeSuPasswordResponse(nonce: String, allowed: Boolean): ExecResult =
    withContext(Dispatchers.IO) {
        val json = JSONObject().apply {
            put("nonce", nonce)
            put("allowed", allowed)
            put("time", System.currentTimeMillis() / 1000L)
        }.toString()
        val encoded = encodeBase64(json.toByteArray(Charsets.UTF_8))
        execRoot(
            "mkdir -p /data/adb/ksu && printf '%s' '$encoded' | base64 -d > $SU_PASSWORD_RESPONSE_PATH " +
                "&& chmod 600 $SU_PASSWORD_RESPONSE_PATH && chown root:root $SU_PASSWORD_RESPONSE_PATH"
        )
    }

suspend fun markSuPasswordUidVerified(uid: Int): ExecResult? = withContext(Dispatchers.IO) {
    if (uid <= 0) return@withContext null
    val snapshot = loadSuPasswordSnapshot()
    val config = snapshot.config
    if (!config.enabled || !config.hasPassword) return@withContext null
    val verified = config.verifiedForBoot(snapshot.currentBootId)
    if (verified.contains(uid)) return@withContext null
    saveSuPasswordConfig(
        config.copy(
            bootId = snapshot.currentBootId,
            verifiedUids = (verified + uid).distinct(),
        )
    )
}

suspend fun clearSuPasswordUidVerified(uid: Int): ExecResult? = withContext(Dispatchers.IO) {
    if (uid <= 0) return@withContext null
    val snapshot = loadSuPasswordSnapshot()
    val config = snapshot.config
    if (!config.enabled || !config.hasPassword) return@withContext null
    val verified = config.verifiedForBoot(snapshot.currentBootId)
    if (!verified.contains(uid)) return@withContext null
    saveSuPasswordConfig(
        config.copy(
            bootId = snapshot.currentBootId,
            verifiedUids = verified.filterNot { it == uid },
        )
    )
}

suspend fun withNewPassword(password: String, config: SuPasswordConfig): SuPasswordConfig? =
    withContext(Dispatchers.Default) {
        if (password.length < SU_PASSWORD_MIN_LENGTH) return@withContext null
        val salt = ByteArray(PASSWORD_SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = derivePasswordHash(password, salt)
        config.copy(
            enabled = true,
            managerUid = Process.myUid(),
            salt = encodeBase64(salt),
            passwordHash = encodeBase64(hash),
            bootId = "",
            verifiedUids = emptyList(),
        )
    }
