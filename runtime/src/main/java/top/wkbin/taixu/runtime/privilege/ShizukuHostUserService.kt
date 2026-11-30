package top.wkbin.taixu.runtime.privilege

import android.content.Context
import android.os.ParcelFileDescriptor
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import top.wkbin.taixu.runtime.update.SelfUpdatePolicy

/**
 * 运行在 Shizuku shell UID（或 Sui root UID）下的 UserService。
 *
 * 该类不能依赖常规 Android 应用 Context；它只负责执行受控 shell 并通过 Binder
 * 返回有界结果，权限选择、审批与审计全部留在应用进程。
 */
class ShizukuHostUserService : IShizukuHostService.Stub {
    private val runner = HostProcessRunner { command ->
        ProcessBuilder("/system/bin/sh", "-c", command).start()
    }
    @Suppress("unused")
    constructor()

    /** Shizuku 13+ 会优先使用带 Context 的构造器。 */
    @Suppress("unused")
    constructor(context: Context) : this()

    override fun execute(operationId: String, command: String): String = runner.execute(operationId, command).let { result ->
        encode(result.success, result.exitCode, result.stdout, result.stderr)
    }

    override fun cancel(operationId: String): Boolean = runner.cancel(operationId)

    override fun installApk(apkFd: ParcelFileDescriptor?, sizeBytes: Long, userId: Int): String {
        if (apkFd == null || sizeBytes !in 1L..SelfUpdatePolicy.MAX_APK_BYTES || userId !in 0..21474) {
            return encode(false, -1, "", "无效的自更新安装参数")
        }
        return runCatching {
            val argv = listOf("/system/bin/cmd", "package", "install", "-r", "--user", userId.toString(), "-S", sizeBytes.toString(), "-")
            val process = ProcessBuilder(argv).redirectErrorStream(true).start()
            ParcelFileDescriptor.AutoCloseInputStream(apkFd).use { input ->
                process.outputStream.use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = sizeBytes
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (read < 0) error("APK 流提前结束")
                        if (read > 0) {
                            out.write(buffer, 0, read)
                            remaining -= read
                        }
                    }
                    if (input.read() != -1) error("APK 流大小超出声明值")
                    out.flush()
                }
            }
            val finished = process.waitFor(SelfUpdatePolicy.INSTALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                return encode(false, -1, "", "PackageInstaller 超时")
            }
            val text = process.inputStream.bufferedReader().readText().take(SelfUpdatePolicy.MAX_OUTPUT_BYTES)
            val exitCode = process.exitValue()
            encode(exitCode == 0 && text.trim() == "Success", exitCode, text, "")
        }.getOrElse { err ->
            encode(false, -1, "", err.message ?: err.javaClass.simpleName)
        }
    }

    override fun destroy() {
        System.exit(0)
    }

    private fun encode(success: Boolean, exitCode: Int, stdout: String, stderr: String): String =
        JSONObject()
            .put("success", success)
            .put("exitCode", exitCode)
            .put("stdout", stdout)
            .put("stderr", stderr)
            .toString()

}
