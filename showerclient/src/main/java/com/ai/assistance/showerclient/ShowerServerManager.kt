package com.ai.assistance.showerclient

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.ai.assistance.shower.IShowerService
import com.ai.assistance.shower.ShowerBinderContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.CRC32

/**
 * Helper to manage the lifecycle of the Shower server (shower-server.jar) on the device.
 *
 * This implementation is host-agnostic: it relies only on [ShellRunner] and Binder
 * registration via [ShowerBinderRegistry]. The host app is responsible for:
 * - Providing a [ShellRunner] via [ShowerEnvironment.shellRunner]
 * - Packaging `shower-server.jar` into its assets
 */
object ShowerServerManager {

    private const val TAG = "ShowerServerManager"
    private const val ASSET_JAR_NAME = "shower-server.jar"
    private const val LOCAL_JAR_NAME = "shower-server.jar"
    private const val SERVER_MAIN_CLASS = "com.ai.assistance.shower.Main"
    private const val ACTION_SHOWER_BINDER_READY =
        "com.ai.assistance.operit.action.SHOWER_BINDER_READY"
    private const val EXTRA_BINDER_CONTAINER = "binder_container"

    /**
     * 终止旧 server。模式里用 `[c]` 字符类把首字母拆开，避免 `pkill -f` 匹配到
     * **执行它的那条 `sh -c` 命令行本身**（原写法会自杀，exit=143/SIGTERM，
     * 且 `|| true` 永远没机会执行）。
     */
    private const val KILL_SERVER_CMD = "pkill -f \"[c]om.ai.assistance.shower.Main\" || true"

    /** 启动命令里用于判定外层 shell 已经把 server 放进后台的自标记。 */
    private const val START_OK_MARK = "SHOWER_START_OK"

    /** 读回 server 落盘日志的尾部字节数。 */
    private const val SERVER_LOG_TAIL_BYTES = 4096

    @Volatile
    var additionalTargetPackages: Set<String> = emptySet()

    /** 上次成功拉起的 assets jar CRC；变更则强制杀旧进程重部署。 */
    @Volatile
    private var deployedAssetCrc: Long = -1L

    /** 当前活跃 server 的日志落盘路径，供建屏异常时回读服务端栈。 */
    @Volatile
    private var activeLogPath: String? = null

    /**
     * Ensure the Shower server is started in the background.
     * Returns true if the start command was issued successfully and a Binder
     * was received within the timeout window.
     */
    suspend fun ensureServerStarted(context: Context, onFailure: (String) -> Unit = {}): Boolean {
        val assetCrc = assetJarCrc(context.applicationContext)
        // 0) Binder 仍活着且 jar 未变：直接复用；jar 变了必须重部署（否则 APK 更新后仍跑旧 server）。
        if (ShowerBinderRegistry.hasAliveService() && deployedAssetCrc == assetCrc) {
            ShowerLog.d(TAG, "Shower Binder already cached and alive, skipping start")
            return true
        }
        if (ShowerBinderRegistry.hasAliveService() && deployedAssetCrc != assetCrc) {
            ShowerLog.w(TAG, "Asset jar CRC changed ($deployedAssetCrc -> $assetCrc); restarting server")
            ShowerBinderRegistry.setService(null)
        }

        val runner = ShowerEnvironment.shellRunner
        if (runner == null) {
            ShowerLog.e(TAG, "No ShellRunner configured in ShowerEnvironment; cannot start server")
            onFailure("未配置 Shower ShellRunner")
            return false
        }

        val appContext = context.applicationContext
        // 1) Kill existing server (ignore errors about missing process).
        val killCmd = KILL_SERVER_CMD
        ShowerLog.d(TAG, "Stopping existing Shower server (if any) with command: $killCmd")
        runner.run(killCmd, ShellIdentity.DEFAULT)

        // 2) 选一个「存在且可写」的工作目录。
        //    /data/local/tmp 在部分设备上缺失（见 ShowerEnvironment.workDirCandidates 注释）。
        //    只有探测命令跑完且没有成功标记，才是目录不可写。
        //    UserService 启动超时等通道失败必须单独说明，避免误导成目录权限问题。
        val workDir = when (
            val selected = selectShowerWorkDir(
                candidates = ShowerEnvironment.workDirCandidates,
                onAttempt = ::logWorkDirAttempt,
            ) { dir -> runner.run(showerWorkDirProbeCommand(dir), ShellIdentity.SHELL) }
        ) {
            is ShowerWorkDirStatus.Ready -> selected.path
            is ShowerWorkDirStatus.Unavailable -> {
                onFailure(selected.message)
                ShowerLog.e(TAG, selected.message)
                return false
            }
        }

        // 3) Remove any stale jar and log in the resolved work dir.
        val remoteJarPath = "$workDir/$LOCAL_JAR_NAME"
        val remoteLogPath = "$workDir/shower.log"
        activeLogPath = remoteLogPath
        val cleanupCmd = "rm -f $remoteJarPath $remoteLogPath || true"
        ShowerLog.d(TAG, "Cleaning up previous Shower jar and log with command: $cleanupCmd")
        val cleanupResult = runner.run(cleanupCmd, ShellIdentity.DEFAULT)
        if (!cleanupResult.success) {
            ShowerLog.w(
                TAG,
                "Cleanup of Shower jar/log may have failed (exitCode=${cleanupResult.exitCode}). stdout='${cleanupResult.stdout}', stderr='${cleanupResult.stderr}'"
            )
        }

        // 4) Copy the jar into the work dir using shell identity, so that the resulting
        //    file is owned by the shell user.
        val jarFile = try {
            copyJarToExternalDir(appContext)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ShowerLog.e(TAG, "Failed to copy shower-server.jar from assets", e)
            onFailure("无法准备 shower-server.jar（${e.message}）")
            return false
        }
        val copyCmd = "cp \"${jarFile.absolutePath}\" $remoteJarPath"
        ShowerLog.d(TAG, "Copying Shower jar with shell identity using command: $copyCmd")
        val copyResult = try {
            runner.run(copyCmd, ShellIdentity.SHELL)
        } finally {
            jarFile.delete()
        }
        if (!copyResult.success) {
            onFailure("无法复制 Shower 服务文件（exit=${copyResult.exitCode}）：${copyResult.stderr.take(500)}")
            ShowerLog.e(
                TAG,
                "Failed to copy Shower jar to $remoteJarPath (exitCode=${copyResult.exitCode}). stdout='${copyResult.stdout}', stderr='${copyResult.stderr}'"
            )
            return false
        }

        // 5) 在发启动命令之前先动态注册交接接收器。
        //    Manifest 接收器在进程处于后台时可能收不到 shell 进程发出的广播；
        //    动态接收器与进程同生共死，只要 App 还活着就能接到 Binder。
        val handoff = registerBinderHandoff(appContext)
        try {
            // 6) 用 setsid 把 server 拉到新会话。
            //    太墟的 HostProcessRunner 在命令结束时会对仍存活的 shell 调 destroy()，
            //    Android 的实现是 killProcessGroup：server 若留在同一个进程组里会被一起杀掉，
            //    表现为「命令成功但 Binder 永远等不到」。setsid 后即使外层 shell 被回收，
            //    app_process 也不在那个进程组里。stdin/stdout 全部重定向，避免管道被排空超时
            //    关闭后给 server 送 SIGPIPE。
            val targetPackagesArg = appContext.packageName
            // CLASSPATH 必须是简单命令的赋值前缀。写成 `setsid CLASSPATH=...` 时
            // setsid 会把赋值当成参数，server 的 classpath 是空的，直接 ClassNotFound。
            val detached = "CLASSPATH=$remoteJarPath setsid app_process / $SERVER_MAIN_CLASS " +
                "$targetPackagesArg </dev/null > $remoteLogPath 2>&1"
            val attached = "CLASSPATH=$remoteJarPath app_process / $SERVER_MAIN_CLASS " +
                "$targetPackagesArg </dev/null > $remoteLogPath 2>&1"
            val startCmd = "if command -v setsid >/dev/null 2>&1; then $detached & else $attached & fi; " +
                "echo $START_OK_MARK; exit 0"
            ShowerLog.d(TAG, "Starting Shower server with command: $startCmd")
            val startResult = runner.run(startCmd, ShellIdentity.SHELL)
            if (!startResult.success && !startResult.stdout.contains(START_OK_MARK)) {
                onFailure("Shower 启动命令失败（exit=${startResult.exitCode}）：${startResult.stderr.take(500)}")
                ShowerLog.e(
                    TAG,
                    "Failed to start Shower server (exitCode=${startResult.exitCode}). stdout='${startResult.stdout}', stderr='${startResult.stderr}'"
                )
                return false
            }

            // 7) Poll for up to 10 seconds for the Binder handoff broadcast to be received and cached.
            for (attempt in 0 until 50) { // 50 * 200ms = 10s
                delay(200)
                if (ShowerBinderRegistry.hasAliveService()) {
                    deployedAssetCrc = assetCrc
                    ShowerLog.d(
                        TAG,
                        "Shower Binder cached and alive after ~${(attempt + 1) * 200}ms crc=$assetCrc"
                    )
                    return true
                }
            }

            val serverLog = readServerLog(runner, remoteLogPath)
            onFailure("Shower 启动后 10 秒内未收到 Binder。服务日志：\n$serverLog")
            ShowerLog.e(
                TAG,
                "Shower Binder was not received within the expected time。\n" +
                    "--- $remoteLogPath ---\n$serverLog"
            )
            return false
        } finally {
            runCatching { appContext.unregisterReceiver(handoff) }
        }
    }

    /**
     * 进程内接收 SHOWER_BINDER_READY。与 Manifest 接收器并行，不替代它：
     * 谁先把活着的 Binder 放进 [ShowerBinderRegistry] 谁生效。
     */
    private fun registerBinderHandoff(context: Context): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != ACTION_SHOWER_BINDER_READY) return
                if (!isTrustedBinderSender(intent)) return
                try {
                    val container = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(EXTRA_BINDER_CONTAINER, ShowerBinderContainer::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra<ShowerBinderContainer>(EXTRA_BINDER_CONTAINER)
                    }
                    val service = container?.binder?.let { IShowerService.Stub.asInterface(it) }
                    val alive = service?.asBinder()?.isBinderAlive == true
                    ShowerLog.d(TAG, "dynamic handoff: service=$service alive=$alive")
                    if (service != null && alive) {
                        ShowerBinderRegistry.setService(service)
                    }
                } catch (t: Throwable) {
                    ShowerLog.w(TAG, "dynamic handoff failed", t)
                }
            }
        }
        val filter = IntentFilter(ACTION_SHOWER_BINDER_READY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        return receiver
    }

    /**
     * API 34+ 能读到发送者 uid 时，只接受 shell / root / system，以及来源未回填的 -1。
     * 读不到（低版本，或 @hide 方法不存在）则放行，与 Operit 的接收器一致。
     */
    private fun isTrustedBinderSender(intent: Intent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val uid = runCatching {
            intent.javaClass.getMethod("getSentFromUid").invoke(intent) as Int
        }.getOrNull() ?: return true
        val trusted = uid == -1 || uid == 0 || uid == 1000 || uid == 2000
        if (!trusted) {
            ShowerLog.w(TAG, "拒绝来源不明的 Binder 广播：sentFromUid=$uid")
        }
        return trusted
    }

    /** 读回当前活跃 server 日志尾部，供 ensureDisplay 返回 -1 时在宿主侧定位根因。 */
    suspend fun readRecentServerLog(): String? {
        val runner = ShowerEnvironment.shellRunner ?: return null
        val path = activeLogPath
            ?: ShowerEnvironment.workDirCandidates.firstOrNull()?.let { "$it/shower.log" }
            ?: return null
        val text = readServerLog(runner, path)
        return text.takeIf { it.isNotBlank() && it != "(空)" }
    }

    /** 读回 server 落盘日志的尾部，用于定位启动失败原因；本身绝不抛异常。 */
    private suspend fun readServerLog(runner: ShellRunner, path: String): String {
        val result = runner.run("tail -c $SERVER_LOG_TAIL_BYTES $path 2>/dev/null", ShellIdentity.DEFAULT)
        return when {
            !result.success -> "(读取失败 exit=${result.exitCode})"
            result.stdout.isBlank() -> "(空)"
            else -> result.stdout
        }
    }

    /**
     * Stop the Shower server process if running.
     */
    suspend fun stopServer(): Boolean {
        val runner = ShowerEnvironment.shellRunner
        if (runner == null) {
            ShowerLog.e(TAG, "No ShellRunner configured in ShowerEnvironment; cannot stop server")
            return false
        }
        val cmd = KILL_SERVER_CMD
        val result = runner.run(cmd, ShellIdentity.DEFAULT)
        if (!result.success) {
            ShowerLog.e(TAG, "Failed to stop Shower server: ${result.stderr}")
        }
        return result.success
    }

    private fun logWorkDirAttempt(dir: String, result: ShellCommandResult, step: ShowerWorkDirStep) {
        when (step) {
            is ShowerWorkDirStep.Use -> ShowerLog.d(TAG, "resolveWorkDir: 选用 $dir")
            ShowerWorkDirStep.TryNext -> ShowerLog.w(
                TAG,
                "resolveWorkDir: $dir 不可写（exit=${result.exitCode}），尝试下一个候选",
            )
            is ShowerWorkDirStep.ChannelUnavailable -> ShowerLog.w(
                TAG,
                "resolveWorkDir: $dir 探测未执行：${step.detail.take(200)}",
            )
        }
    }

    /** Use app-owned external storage first, then fall back after an actual write failure. */
    private suspend fun copyJarToExternalDir(context: Context): File = withContext(Dispatchers.IO) {
        val candidates = listOfNotNull(
            context.getExternalFilesDir(null)?.let { File(it, "shower") },
            File("/sdcard/Download/TaiXu"),
            File(context.cacheDir, "shower"),
        )
        stageShowerJar(candidates) { context.assets.open(ASSET_JAR_NAME) }.also {
            ShowerLog.d(TAG, "Copied $ASSET_JAR_NAME to ${it.absolutePath}")
        }
    }

    private fun assetJarCrc(context: Context): Long {
        return try {
            context.assets.open(ASSET_JAR_NAME).use { input ->
                val crc = CRC32()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    crc.update(buf, 0, n)
                }
                crc.value
            }
        } catch (e: Exception) {
            ShowerLog.w(TAG, "assetJarCrc failed: ${e.message}")
            -1L
        }
    }
}
