package top.wkbin.taixu.runtime.tawcroot

import android.os.Build
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.common.shell.ShellQuote
import top.wkbin.taixu.core.model.StorageMountBinding
import top.wkbin.taixu.runtime.EnvironmentResolver
import top.wkbin.taixu.runtime.backend.GuestCommandBuilder
import top.wkbin.taixu.runtime.proot.ProotCommandBuilder
import top.wkbin.taixu.runtime.proot.ProotMountLayout
import top.wkbin.taixu.runtime.shell.SessionConfig
import top.wkbin.taixu.runtime.shell.ShellCommand

/**
 * `tawcroot` 无 `ptrace` 客态命令构造器（实验性，基于 seccomp + SIGSYS 路径翻译）：
 *
 * 与 [ProotCommandBuilder] 共用同一套 rootfs 目录、环境配置与挂载体；遇到以下任一情况
 * 自动无缝回退 [prootFallback]，绝不阻断用户执行：
 * 1. `emulatorBinary != null`（x86_64 QEMU 仿真必须走 PRoot）；
 * 2. 系统 API < 29 或未打包 `libtawcroot.so`；
 * 3. `dev-view/` 符号链接创建失败或存在非目录自定义挂载绑定。
 */
class TawcrootCommandBuilder private constructor(
    private val prootFallback: ProotCommandBuilder,
    private val environmentResolver: EnvironmentResolver,
    private val nativeLibraryDirProvider: () -> String?,
    private val apiLevelProvider: () -> Int,
    private val logWarning: (String) -> Unit,
    private val devViewEnsure: (TawcrootDevView.Spec) -> Boolean,
) : GuestCommandBuilder {

    constructor(
        prootFallback: ProotCommandBuilder,
        environmentResolver: EnvironmentResolver,
        context: android.content.Context,
        logger: AppLogger,
    ) : this(
        prootFallback = prootFallback,
        environmentResolver = environmentResolver,
        nativeLibraryDirProvider = { context.applicationContext.applicationInfo?.nativeLibraryDir },
        apiLevelProvider = { Build.VERSION.SDK_INT },
        logWarning = logger::w,
        devViewEnsure = TawcrootDevView::ensureLinks,
    )

    override fun build(
        prootBinary: File,
        rootfsDir: File,
        workspaceDir: File,
        homeDir: File,
        optDir: File,
        tmpDir: File,
        attachmentsDir: File,
        sharedSkillsDir: File?,
        command: ShellCommand,
        mounts: List<StorageMountBinding>,
        emulatorBinary: File?,
        hostCredential: Map<String, String>,
    ): List<String> {
        val binary = resolveBinaryOrNull(emulatorBinary, mounts)
            ?: return prootFallback.build(
                prootBinary, rootfsDir, workspaceDir, homeDir, optDir, tmpDir,
                attachmentsDir, sharedSkillsDir, command, mounts, emulatorBinary, hostCredential,
            )

        val devViewDir = File(rootfsDir.parentFile ?: rootfsDir, "dev-view")
        if (!devViewEnsure(TawcrootDevView.buildSpec(devViewDir))) {
            warnOnce("tawcroot dev-view 初始化失败，回退 PRoot")
            return prootFallback.build(
                prootBinary, rootfsDir, workspaceDir, homeDir, optDir, tmpDir,
                attachmentsDir, sharedSkillsDir, command, mounts, emulatorBinary, hostCredential,
            )
        }

        val environment = sanitizeEnv(
            environmentResolver.merge(provider = command.environment) + hostCredential,
        )
        val rawBody = buildShellPayload(
            workingDirectory = command.workingDirectory,
            commandLine = command.commandLine,
            environment = environment,
            ptyWrapped = command.forcePty,
        )
        return assembleArgv(
            binary = binary,
            useNewSession = true,
            rootfsDir = rootfsDir,
            devViewDir = devViewDir,
            workspaceDir = workspaceDir,
            homeDir = homeDir,
            optDir = optDir,
            tmpDir = tmpDir,
            attachmentsDir = attachmentsDir,
            sharedSkillsDir = sharedSkillsDir,
            mounts = mounts,
            shellPayload = rawBody,
        )
    }

    override fun buildInteractive(
        prootBinary: File,
        rootfsDir: File,
        workspaceDir: File,
        homeDir: File,
        optDir: File,
        tmpDir: File,
        attachmentsDir: File,
        sharedSkillsDir: File?,
        config: SessionConfig,
        ptyMarker: String?,
        nativePty: Boolean,
        mounts: List<StorageMountBinding>,
        emulatorBinary: File?,
        hostCredential: Map<String, String>,
    ): List<String> {
        val binary = resolveBinaryOrNull(emulatorBinary, mounts)
            ?: return prootFallback.buildInteractive(
                prootBinary, rootfsDir, workspaceDir, homeDir, optDir, tmpDir,
                attachmentsDir, sharedSkillsDir, config, ptyMarker, nativePty, mounts, emulatorBinary, hostCredential,
            )

        val devViewDir = File(rootfsDir.parentFile ?: rootfsDir, "dev-view")
        if (!devViewEnsure(TawcrootDevView.buildSpec(devViewDir))) {
            warnOnce("tawcroot 交互会话 dev-view 初始化失败，回退 PRoot")
            return prootFallback.buildInteractive(
                prootBinary, rootfsDir, workspaceDir, homeDir, optDir, tmpDir,
                attachmentsDir, sharedSkillsDir, config, ptyMarker, nativePty, mounts, emulatorBinary, hostCredential,
            )
        }

        val cols = config.columns.coerceIn(20, 400)
        val rows = config.rows.coerceIn(5, 200)
        val environment = sanitizeEnv(
            environmentResolver.merge(provider = config.environment, interactive = true) + hostCredential,
        )
        val bannerPrelude = if (config.showBanner) "cat $GUEST_MOTD 2>/dev/null; " else ""
        val commandLine = if (nativePty) {
            bannerPrelude + config.commandLine
        } else {
            val marker = ptyMarker?.also { require(PTY_MARKER.matches(it)) { "PTY marker path is invalid" } }
            val markerPrelude = marker?.let { "tty > $it; " }.orEmpty()
            val scriptEmbed = config.commandLine.replace("'", "'\\''")
            bannerPrelude +
                "if command -v script >/dev/null 2>&1; then " +
                "exec script -qfec '$markerPrelude stty cols $cols rows $rows; $scriptEmbed' /dev/null; " +
                "else ${config.commandLine}; fi"
        }

        val payload = buildShellPayload(
            workingDirectory = config.workingDirectory,
            commandLine = commandLine,
            environment = environment,
            ptyWrapped = false,
        )
        return assembleArgv(
            binary = binary,
            useNewSession = !nativePty,
            rootfsDir = rootfsDir,
            devViewDir = devViewDir,
            workspaceDir = workspaceDir,
            homeDir = homeDir,
            optDir = optDir,
            tmpDir = tmpDir,
            attachmentsDir = attachmentsDir,
            sharedSkillsDir = sharedSkillsDir,
            mounts = mounts,
            shellPayload = payload,
        )
    }

    private fun resolveBinaryOrNull(emulatorBinary: File?, mounts: List<StorageMountBinding>): File? {
        if (emulatorBinary != null) return null
        val hasFileMount = mounts.any { m ->
            if (!m.enabled) return@any false
            val f = File(m.hostPath)
            f.exists() && !f.isDirectory
        }
        if (hasFileMount) return null
        val dir = nativeLibraryDirProvider()
        if (TawcrootAvailability.check(dir, apiLevelProvider()) != TawcrootAvailability.Status.READY) {
            return null
        }
        return TawcrootAvailability.binaryFile(dir)
    }

    private fun assembleArgv(
        binary: File,
        useNewSession: Boolean,
        rootfsDir: File,
        devViewDir: File,
        workspaceDir: File,
        homeDir: File,
        optDir: File,
        tmpDir: File,
        attachmentsDir: File,
        sharedSkillsDir: File?,
        mounts: List<StorageMountBinding>,
        shellPayload: String,
    ): List<String> = buildList {
        add(binary.absolutePath)
        if (useNewSession) add("-s")
        add("-r")
        add(rootfsDir.absolutePath)

        val shmDir = File(rootfsDir.parentFile ?: rootfsDir, "tawc-shm").apply { mkdirs() }
        attachmentsDir.mkdirs()
        tmpDir.mkdirs()
        homeDir.mkdirs()
        workspaceDir.mkdirs()
        optDir.mkdirs()

        addBind("${devViewDir.absolutePath}:/dev")
        addBind("/proc:/proc")
        addBind("/sys:/sys")
        addBind("${shmDir.absolutePath}:/dev/shm")
        addBind("${tmpDir.absolutePath}:/tmp")
        addBind("${workspaceDir.absolutePath}:/workspace")
        addBind("${homeDir.absolutePath}:/root")
        addBind("${optDir.absolutePath}:/opt/taixu")
        addBind("${attachmentsDir.absolutePath}:/attachments")
        if (sharedSkillsDir != null) {
            sharedSkillsDir.mkdirs()
            addBind("${sharedSkillsDir.absolutePath}:/attachments/skills")
        }

        val boundHost = linkedSetOf<String>()
        for (path in ProotMountLayout.hostSystemPaths) {
            val f = File(path)
            if (f.isDirectory && ProotMountLayout.isBindableHostPath(f) && boundHost.add(path)) {
                addBind("$path:$path")
            }
        }
        for (binding in mounts.filter { it.enabled }) {
            if (StorageMountBinding.validationError(binding) != null) continue
            val guest = StorageMountBinding.normalizeGuestPath(binding.guestPath) ?: continue
            val host = File(binding.hostPath).canonicalFile
            if (host.isDirectory && host.canRead()) {
                addBind("${host.absolutePath}:$guest")
            }
        }

        add("--")
        add(GUEST_SHELL)
        add("-lc")
        add(shellPayload)
    }

    private fun MutableList<String>.addBind(spec: String) {
        add("-b")
        add(spec)
    }

    private fun sanitizeEnv(env: Map<String, String>): Map<String, String> =
        env.filterKeys { !it.startsWith("PROOT_") }

    private fun buildShellPayload(
        workingDirectory: String,
        commandLine: String,
        environment: Map<String, String>,
        ptyWrapped: Boolean,
    ): String {
        val exports = environment.entries.joinToString("; ") { (key, value) ->
            require(ENVIRONMENT_KEY.matches(key)) { "Invalid environment variable name: $key" }
            "export $key=${ShellQuote.of(value)}"
        }
        val body = if (ptyWrapped) {
            "if command -v script >/dev/null 2>&1; then exec script -qfec ${ShellQuote.of(commandLine)} /dev/null; else $commandLine; fi"
        } else {
            commandLine
        }
        val cdPrefix = if (workingDirectory.isNotBlank()) "cd ${ShellQuote.of(workingDirectory)} 2>/dev/null || true; " else ""
        return if (exports.isBlank()) "$cdPrefix$body" else "$exports; $cdPrefix$body"
    }

    private fun warnOnce(msg: String) {
        if (fallbackWarnLogged.compareAndSet(false, true)) {
            logWarning(msg)
        }
    }

    internal companion object {
        const val GUEST_SHELL = "/bin/sh"
        const val GUEST_MOTD = "/opt/taixu/motd"
        val PTY_MARKER = Regex("/opt/taixu/\\.pty-[A-Za-z0-9-]{8,64}")
        val ENVIRONMENT_KEY = Regex("[A-Za-z_][A-Za-z0-9_]*")
        private val fallbackWarnLogged = AtomicBoolean(false)

        fun forTest(
            prootFallback: ProotCommandBuilder,
            environmentResolver: EnvironmentResolver,
            nativeLibraryDirProvider: () -> String?,
            apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT },
            logWarning: (String) -> Unit = {},
            devViewEnsure: (TawcrootDevView.Spec) -> Boolean = TawcrootDevView::ensureLinks,
        ): TawcrootCommandBuilder = TawcrootCommandBuilder(
            prootFallback = prootFallback,
            environmentResolver = environmentResolver,
            nativeLibraryDirProvider = nativeLibraryDirProvider,
            apiLevelProvider = apiLevelProvider,
            logWarning = logWarning,
            devViewEnsure = devViewEnsure,
        )
    }
}
