package top.wkbin.taixu.runtime.update

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale

enum class SelfUpdateChannel(val wire: String) {
    SHIZUKU("shizuku"),
    ROOT("root"),
    WIRELESS_ADB("wireless_adb"),
    SYSTEM_INSTALLER("system_installer");

    companion object {
        fun parse(wire: String?): SelfUpdateChannel =
            entries.firstOrNull { it.wire == wire } ?: SYSTEM_INSTALLER
    }
}

enum class SelfUpdateReconcileState(val wire: String) {
    NONE("none"),
    PENDING("pending"),
    INSTALLED("installed"),
    SUPERSEDED("superseded"),
    FAILED("failed"),
    UNKNOWN("unknown");

    companion object {
        fun parse(wire: String?): SelfUpdateReconcileState =
            entries.firstOrNull { it.wire == wire } ?: NONE
    }
}

class SelfUpdateException(
    val code: String,
    override val message: String,
) : IllegalStateException(message)

data class SelfUpdateApkIdentity(
    val packageName: String,
    val versionCode: Long,
    val versionName: String? = null,
    val signers: Set<String>,
    val abis: Set<String> = emptySet(),
)

data class SelfUpdatePendingRecord(
    val requestId: String,
    val state: SelfUpdateReconcileState,
    val channel: SelfUpdateChannel,
    val versionCode: Long,
    val sha256: String,
    val signers: Set<String>,
    val sizeBytes: Long,
    val verifiedLastUpdateTime: Long = 0L,
    val errorMessage: String? = null,
)

data class SelfUpdateOutcome(
    val submitted: Boolean,
    val installedImmediately: Boolean,
    val reconcileState: SelfUpdateReconcileState,
    val channel: SelfUpdateChannel,
    val sha256: String,
    val versionCode: Long,
    val message: String,
    val fallbackToSystemInstaller: Boolean = false,
)

/**
 * 自更新安全边界与事务核账规则（纯 Kotlin，可直接在 JVM 单测）。
 */
object SelfUpdatePolicy {
    const val MAX_APK_BYTES = 512L * 1024L * 1024L
    const val INSTALL_TIMEOUT_MS = 180_000L
    const val MAX_OUTPUT_BYTES = 16 * 1024
    const val REQUIRED_ABI = "arm64-v8a"

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun normalizeDigest(value: String): String {
        val trimmed = value.trim()
        if (!SHA256_REGEX.matches(trimmed)) {
            throw SelfUpdateException("invalidDigest", "SHA-256 校验值格式无效")
        }
        return trimmed.lowercase(Locale.ROOT)
    }

    fun sameSigner(candidateSigners: Set<String>, installedSigners: Set<String>): Boolean =
        candidateSigners.isNotEmpty() && installedSigners.isNotEmpty() && candidateSigners == installedSigners

    fun validateCandidate(
        candidate: SelfUpdateApkIdentity,
        installed: SelfUpdateApkIdentity,
        expectedAbi: String? = REQUIRED_ABI,
        expectedSha256: String? = null,
        actualSha256: String? = null,
        allowSameVersion: Boolean = false,
    ) {
        if (candidate.packageName != installed.packageName) {
            throw SelfUpdateException(
                "packageMismatch",
                "安装包包名不一致（${candidate.packageName} != ${installed.packageName}）",
            )
        }
        if (!sameSigner(candidate.signers, installed.signers)) {
            throw SelfUpdateException("signatureMismatch", "安装包签名与当前太墟应用不一致，已拒绝安装")
        }
        val versionValid = if (allowSameVersion) {
            candidate.versionCode >= installed.versionCode
        } else {
            candidate.versionCode > installed.versionCode
        }
        if (!versionValid) {
            throw SelfUpdateException(
                "notNewer",
                "安装包版本 (${candidate.versionCode}) 不高于当前版本 (${installed.versionCode})，禁止降级安装",
            )
        }
        if (expectedAbi != null && candidate.abis.isNotEmpty() && expectedAbi !in candidate.abis) {
            throw SelfUpdateException(
                "unsupportedAbi",
                "安装包不包含 $expectedAbi 原生库（包含：${candidate.abis.joinToString()}）",
            )
        }
        if (!expectedSha256.isNullOrBlank()) {
            val expected = normalizeDigest(expectedSha256)
            val actual = actualSha256?.let(::normalizeDigest)
            if (actual == null || actual != expected) {
                throw SelfUpdateException("hashMismatch", "安装包 SHA-256 校验失败，文件可能已损坏或被篡改")
            }
        }
    }

    fun copyAndHash(input: InputStream, output: OutputStream, expectedSize: Long): String {
        if (expectedSize !in 1L..MAX_APK_BYTES) {
            throw SelfUpdateException("sizeMismatch", "安装包大小超出安全范围（$expectedSize 字节）")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                total += read
                if (total > expectedSize) {
                    throw SelfUpdateException("sizeMismatch", "安装包在写入过程中发生增长，已中止")
                }
                output.write(buffer, 0, read)
                digest.update(buffer, 0, read)
            }
        }
        if (total != expectedSize) {
            throw SelfUpdateException("sizeMismatch", "安装包不完整（预期 $expectedSize 字节，实际 $total 字节）")
        }
        return hex(digest.digest())
    }

    fun hashStream(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return hex(digest.digest())
    }

    fun interpretPmOutput(output: String, exitCode: Int? = null): Pair<Boolean, String?> {
        val text = output.trim()
        if (text == "Success" && (exitCode == null || exitCode == 0)) {
            return true to null
        }
        val msg = when {
            "INSTALL_FAILED_INSUFFICIENT_STORAGE" in text -> "设备存储空间不足"
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in text -> "签名不兼容，系统拒绝覆盖安装"
            "INSTALL_FAILED_VERSION_DOWNGRADE" in text -> "版本号低于当前已安装版本"
            "INSTALL_FAILED_USER_RESTRICTED" in text || "INSTALL_FAILED_VERIFICATION_FAILURE" in text -> "系统安装策略限制或被用户拒绝"
            text.isNotBlank() -> text.take(200)
            else -> "安装器未返回成功回执（exit=$exitCode）"
        }
        return false to msg
    }

    fun canReuseInstalledReceipt(
        pending: SelfUpdatePendingRecord,
        installed: SelfUpdateApkIdentity,
        installedSize: Long?,
        lastUpdateTime: Long?,
    ): Boolean = pending.state == SelfUpdateReconcileState.INSTALLED &&
        pending.verifiedLastUpdateTime > 0L &&
        pending.verifiedLastUpdateTime == lastUpdateTime &&
        pending.sizeBytes > 0L &&
        installedSize == pending.sizeBytes &&
        installed.versionCode == pending.versionCode &&
        sameSigner(installed.signers, pending.signers)

    fun reconcileState(
        pending: SelfUpdatePendingRecord,
        installed: SelfUpdateApkIdentity,
        installedSize: Long?,
        installedHash: String?,
        inFlight: Boolean,
        lastUpdateTime: Long? = null,
    ): SelfUpdateReconcileState = when {
        pending.state == SelfUpdateReconcileState.NONE -> SelfUpdateReconcileState.NONE
        installedHash == null && canReuseInstalledReceipt(pending, installed, installedSize, lastUpdateTime) ->
            SelfUpdateReconcileState.INSTALLED
        pending.signers.isEmpty() -> SelfUpdateReconcileState.UNKNOWN
        installed.versionCode == pending.versionCode &&
            sameSigner(installed.signers, pending.signers) &&
            installedSize == pending.sizeBytes &&
            installedHash != null &&
            installedHash == pending.sha256 -> SelfUpdateReconcileState.INSTALLED
        installed.versionCode > pending.versionCode &&
            sameSigner(installed.signers, pending.signers) -> SelfUpdateReconcileState.SUPERSEDED
        pending.state == SelfUpdateReconcileState.FAILED -> SelfUpdateReconcileState.FAILED
        inFlight -> SelfUpdateReconcileState.PENDING
        else -> SelfUpdateReconcileState.UNKNOWN
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }
}
