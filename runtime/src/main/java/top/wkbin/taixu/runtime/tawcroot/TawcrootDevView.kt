package top.wkbin.taixu.runtime.tawcroot

import java.io.File
import java.nio.file.Files

/**
 * `tawcroot` `/dev` 符号链接视图构造器（净室移植自 dsh-Go `TawcrootLaunch.DevView`）：
 *
 * `tawcroot` 仅支持目录级 `-b` 挂载；因此把 `/dev` 的常用字符设备与 `/proc/self/fd`
 * 映射到宿主私有 `dev-view/` 目录中的符号链接，再整体 `-b <devView>:/dev`。
 */
object TawcrootDevView {
    private val STANDARD_DEVICES = listOf("null", "zero", "full", "urandom", "tty", "ptmx", "pts")

    data class Spec(
        val directory: File,
        val links: Map<String, String>,
    )

    fun buildSpec(
        directory: File,
        deviceExists: (String) -> Boolean = { dev -> File("/dev", dev).exists() },
    ): Spec {
        val links = linkedMapOf<String, String>()
        for (dev in STANDARD_DEVICES) {
            if (deviceExists(dev)) {
                links[dev] = "/dev/$dev"
            }
        }
        links["random"] = "/dev/urandom"
        links["fd"] = "/proc/self/fd"
        links["stdin"] = "/proc/self/fd/0"
        links["stdout"] = "/proc/self/fd/1"
        links["stderr"] = "/proc/self/fd/2"
        return Spec(directory = directory, links = links)
    }

    /** 幂等创建或校验符号链接集合；若宿主机目录本身是符号链接则拒绝操作以防路径穿越。 */
    fun ensureLinks(spec: Spec): Boolean = runCatching {
        val dirPath = spec.directory.toPath()
        check(!Files.isSymbolicLink(dirPath)) { "dev-view 目录不可为符号链接: ${spec.directory.absolutePath}" }
        check(spec.directory.isDirectory || spec.directory.mkdirs()) { "无法创建 dev-view 目录: ${spec.directory.absolutePath}" }

        for ((name, target) in spec.links) {
            val linkPath = File(spec.directory, name).toPath()
            val expected = File(target).toPath()
            val current = runCatching {
                if (Files.isSymbolicLink(linkPath)) Files.readSymbolicLink(linkPath) else null
            }.getOrNull()
            if (current == expected) continue
            Files.deleteIfExists(linkPath)
            Files.createSymbolicLink(linkPath, expected)
        }
        true
    }.getOrDefault(false)
}
