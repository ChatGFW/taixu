package top.wkbin.taixu.runtime


/** Single source of truth for the environment visible inside Debian. */
class EnvironmentResolver() {
    fun runtimePath(): String = listOf(
        "/root/.local/bin",
        "/opt/taixu/bin",
        "/usr/local/sbin",
        "/usr/local/bin",
        "/usr/sbin",
        "/usr/bin",
        "/sbin",
        "/bin",
    ).joinToString(":")

    fun baseEnvironment(interactive: Boolean): Map<String, String> = buildMap {
        put("HOME", "/root")
        put("LANG", "C.UTF-8")
        put("TMPDIR", "/tmp")
        // proot-distro v5.10.3+: Firefox sandbox & shared-memory seals are incompatible with PRoot.
        put("MOZ_FAKE_NO_SANDBOX", "1")
        put("MOZ_SHM_NO_SEALS", "1")
        put("PATH", runtimePath())
        // HostBridge — 沙箱通过 localhost HTTP 桥接触发宿主侧操作（APK 安装、Shell 执行）
        put("TAIXU_BRIDGE_URL", "http://127.0.0.1:7980")
        put("TAIXU_BRIDGE_PORT", "7980")
        // Android 二进制执行参考路径（不加入主 PATH，避免与 Debian 工具冲突）
        // 使用 taixu-android-exec 包装器或 taixu-host shell 来执行 Android 命令
        put("ANDROID_BIN_PATH", "/system/bin:/system/xbin")
        put("ANDROID_LIB_PATH", "/system/lib64:/system/lib:/vendor/lib64:/vendor/lib")
        put("TAIXU_NODE_BOOT_CACHE", GUEST_NODE_BOOT_CACHE_PATH)
        if (interactive) {
            put("TERM", "xterm-256color")
        } else {
            put("TERM", "dumb")
            put("DEBIAN_FRONTEND", "noninteractive")
            put("CI", "true")
            put("NONINTERACTIVE", "1")
        }
    }

    fun merge(
        manifest: Map<String, String> = emptyMap(),
        provider: Map<String, String> = emptyMap(),
        interactive: Boolean = false,
    ): Map<String, String> = buildMap {
        putAll(baseEnvironment(interactive))
        putAll(manifest)
        putAll(provider)
    }

    /** 按需为单次命令幂等注入 Node 启动路径查找缓存 `--import`，不污染交互终端。 */
    fun withNodeBootCache(
        env: Map<String, String>,
        enabled: Boolean = true,
    ): Map<String, String> {
        if (!enabled) return env
        val flag = "--import=$GUEST_NODE_BOOT_CACHE_PATH"
        val current = env["NODE_OPTIONS"]?.trim().orEmpty()
        if (current.contains(GUEST_NODE_BOOT_CACHE_PATH)) return env
        val next = if (current.isEmpty()) flag else "$current $flag"
        return env + ("NODE_OPTIONS" to next)
    }

    companion object {
        const val GUEST_NODE_BOOT_CACHE_PATH = "/opt/taixu/scripts/boot-cache.mjs"
    }
}
