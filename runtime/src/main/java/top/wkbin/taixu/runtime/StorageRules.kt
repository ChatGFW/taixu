package top.wkbin.taixu.runtime

import android.content.Context
import java.io.File
import java.nio.file.Path

internal enum class StorageCleanup { NONE, OLD_LOG, DEPENDENCY, PROJECT_CACHE, BROWSER_SCREENSHOT }

/** 一个路径归属规则：文件按最长前缀只归属一次；[group] 为分类内的二级分组（发行版 / 项目 / 应用）。 */
internal data class StorageRule(
    val root: Path,
    val category: String,
    val name: String,
    val hint: String,
    val cleanup: StorageCleanup = StorageCleanup.NONE,
    val risk: StorageRiskLevel = StorageRiskLevel.READONLY,
    val group: String = APP_GROUP,
) {
    val id: String get() = "$category:$root"

    companion object { const val APP_GROUP = "应用" }
}

/** 分类目录：顺序即 UI 展示与配色顺序。 */
internal val STORAGE_CATEGORY_INFO: Map<String, Pair<String, String>> = linkedMapOf(
    "system" to ("Linux 系统" to "发行版基础系统、系统程序与软件包数据库；通过发行版管理重装或卸载"),
    "toolchains" to ("开发环境与运行时" to "SDK、语言版本管理器与共享运行时；卸载前需检查插件和项目引用"),
    "projects" to ("项目与工作区" to "工程源码、产物与已识别的项目缓存；源码和导出文件由工作区管理"),
    "home" to ("个人目录" to "独立持久化的 home、用户配置与自行安装的用户级程序"),
    "plugins" to ("插件与模型" to "插件程序、私有数据、本地模型与自定义 Skills；请通过所属插件管理"),
    "conversations" to ("会话与附件" to "会话数据库、会话私有附件与生成文件；删除需检查会话引用"),
    "cache" to ("缓存与安装资源" to "依赖下载缓存可按需清理；安装源包、暂存和回滚备份单独保留"),
    "logs" to ("日志与临时文件" to "运行日志、系统日志与临时目录；推荐清理过期归档日志"),
    "app_data" to ("应用数据" to "偏好设置、WebView、运行时元数据与 Android 代码缓存"),
)

internal class StorageRuleSet(
    private val context: Context,
    private val pathManager: RuntimePathManager,
    private val storagePath: (File) -> Path,
    private val children: (File) -> List<File>,
) {
    fun build(): List<StorageRule> = buildList {
        fun rule(file: File, category: String, name: String, hint: String, cleanup: StorageCleanup = StorageCleanup.NONE,
                 risk: StorageRiskLevel = StorageRiskLevel.READONLY, group: String = StorageRule.APP_GROUP) {
            add(StorageRule(storagePath(file), category, name, hint, cleanup, risk, group))
        }
        val preserve = "由所属功能管理；不直接批量删除文件"
        val logHint = "仅清理超过 7 天且未修改的 .log.gz / .log.数字 归档日志；保留当前日志"
        val appRoot = context.filesDir.parentFile!!
        rule(appRoot, "app_data", "应用私有数据", "包含偏好、WebView、备份配置及其他数据，由所属功能管理")
        rule(File(appRoot, "shared_prefs"), "app_data", "偏好设置", "应用配置项，由设置页面维护")
        rule(File(appRoot, "app_webview"), "app_data", "WebView 数据", "内置浏览器的 Cookie、本地存储与网页缓存")
        rule(File(appRoot, "no_backup"), "app_data", "不参与备份的配置", preserve)
        rule(context.filesDir, "app_data", "应用配置与其他文件", preserve)
        rule(pathManager.baseDir, "app_data", "运行时元数据与其他文件", preserve)
        rule(pathManager.binDir, "app_data", "PRoot 运行组件", "运行 Linux 所需的原生组件，随应用更新")
        rule(context.getDatabasePath("taixu.db").parentFile!!, "conversations", "会话与应用数据库", "通过会话管理删除记录，保留数据库及 WAL/SHM 文件")
        runCatching { context.cacheDir }.getOrNull()?.let { cache ->
            rule(cache, "cache", "应用导入与系统缓存", "可能包含正在导入的文件，由所属功能管理")
            rule(
                File(cache, "taixu-browser/screenshots"), "cache", "内置浏览器截图缓存",
                "仅清理超过 7 天且未修改的页面截图（.png）；近期截图保留",
                StorageCleanup.BROWSER_SCREENSHOT, StorageRiskLevel.SAFE,
            )
        }
        runCatching { context.codeCacheDir }.getOrNull()?.let { rule(it, "app_data", "应用代码缓存", "由 Android 管理") }
        rule(pathManager.cacheDir, "cache", "下载与离线安装归档", "保留离线安装与下载中的文件；应由安装管理确认完成后删除")
        rule(File(context.filesDir, "plugins"), "cache", "本地插件源包", "重新安装和插件配方可能依赖源包，请在插件管理中处理")
        rule(pathManager.stagingRootfsDir, "cache", "全局安装暂存", "安装事务所有的数据，不参与一键清理")
        rule(pathManager.tmpDir, "logs", "运行临时文件", "可能被 PRoot 和进程使用，不参与一键清理")
        rule(pathManager.logsDir, "logs", "运行日志", logHint, StorageCleanup.OLD_LOG, StorageRiskLevel.SAFE)
        val attachments = pathManager.attachmentsDir
        val attachmentHint = "可能是唯一副本；请在会话或文件管理中核对后删除"
        rule(attachments, "conversations", "附件与生成文件", attachmentHint, risk = StorageRiskLevel.DANGEROUS)
        rule(File(attachments, "sessions"), "conversations", "会话私有附件", attachmentHint, risk = StorageRiskLevel.DANGEROUS)
        rule(File(attachments, "shared"), "conversations", "共享附件", attachmentHint, risk = StorageRiskLevel.DANGEROUS)
        rule(File(attachments, "legacy"), "conversations", "历史遗留附件", "迁移后已无会话引用的旧附件；核对后可在文件管理中删除", risk = StorageRiskLevel.DANGEROUS)
        rule(File(attachments, "skills"), "plugins", "自定义 Skills", preserve)
        rule(pathManager.workspaceDir, "projects", "工作区其他文件", "包含导出文件和未识别项目；请在工作区管理")
        children(pathManager.workspaceDir).filter { it.isDirectory }.forEach { project -> projectRules(project, ::rule) }
        children(pathManager.distrosDir).filter { it.isDirectory }.forEach { distro -> distroRules(distro, preserve, logHint, ::rule) }
    }

    private fun projectRules(project: File, rule: RuleSink) {
        val group = project.name
        rule(project, "projects", "源码与产物", "源码、依赖和产物；不凭 build/dist/out/target 名称自动删除", StorageCleanup.NONE, StorageRiskLevel.READONLY, group)
        rule(File(project, ".git"), "projects", "Git 版本库", "提交历史与对象库；请通过 Git 管理（如 gc）", StorageCleanup.NONE, StorageRiskLevel.READONLY, group)
        rule(File(project, "node_modules"), "projects", "node_modules 依赖", "可通过包管理器重新安装；由工作区管理", StorageCleanup.NONE, StorageRiskLevel.READONLY, group)
        // 只识别有工程标志的专用缓存，不推断自定义构建输出路径。
        val gradle = listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts").any { File(project, it).isFile }
        if (gradle) rule(File(project, ".gradle"), "projects", "Gradle 缓存",
            "清理项目 .gradle 缓存；下次构建会重新生成。保留 build、dist、out、target 及源码", StorageCleanup.PROJECT_CACHE, StorageRiskLevel.CAUTION, group)
        if (File(project, "pubspec.yaml").isFile) rule(File(project, ".dart_tool"), "projects", "Dart 缓存",
            "清理 .dart_tool；需要重新执行 pub get 和构建", StorageCleanup.PROJECT_CACHE, StorageRiskLevel.CAUTION, group)
    }

    private fun distroRules(distro: File, preserve: String, logHint: String, rule: RuleSink) {
        val id = distro.name
        val rfs = pathManager.rootfsDir(id)
        val home = pathManager.homeDir(id)
        val taixu = pathManager.taixuRootDir(id)
        val none = StorageCleanup.NONE
        val ro = StorageRiskLevel.READONLY
        fun keep(file: File, category: String, name: String, hint: String = preserve) = rule(file, category, name, hint, none, ro, id)
        keep(distro, "system", "系统与其他环境文件", "包含 Linux 系统和自行安装的软件，大小会随使用变化")
        keep(File(rfs, "usr"), "system", "系统程序 /usr", "系统命令、库与 apt 安装的软件；通过包管理器卸载")
        keep(File(rfs, "usr/share/doc"), "system", "软件文档 /usr/share/doc", "随软件包安装的说明文档；由包管理器维护")
        keep(File(rfs, "usr/share/man"), "system", "手册页 /usr/share/man", "man 手册；由包管理器维护")
        keep(File(rfs, "usr/share/locale"), "system", "多语言资源 /usr/share/locale", "界面翻译文件；由包管理器维护")
        keep(File(rfs, "etc"), "system", "系统配置 /etc", "系统与服务配置；请勿直接删除")
        keep(File(rfs, "var/lib"), "system", "软件包数据库 /var/lib", "dpkg/apt 等状态数据；删除会破坏包管理")
        keep(pathManager.metadataDir(id), "system", "发行版元数据", "安装标记与体积快照，由发行版管理维护")
        keep(File(rfs, "root"), "system", "镜像内原始 /root", "该目录被独立 home 挂载覆盖，保留镜像原始数据")
        keep(home, "home", "个人目录 /root", "独立持久化 home 挂载；包含个人文件、配置和未识别依赖")
        keep(File(home, ".config"), "home", "用户配置 ~/.config", "各程序的用户级配置")
        keep(File(home, ".local"), "home", "用户程序与数据 ~/.local", "pip --user、pipx 等用户级安装")
        keep(File(home, ".cache"), "cache", "其他用户缓存 ~/.cache", "各程序自行管理的缓存；需要时请用对应程序清理")
        keep(File(rfs, "home"), "home", "其他用户目录")
        rule(pathManager.rootfsPreviousDir(id), "cache", "升级回滚备份", "删除会失去回滚能力；由升级事务确认并处理", none, StorageRiskLevel.DANGEROUS, id)
        keep(pathManager.stagingRootfsDir(id), "cache", "安装暂存", "可能正在安装或等待恢复，不参与一键清理")
        keep(File(taixu, "imports"), "cache", "插件安装资源", "可能被配方或安装事务使用，不参与一键清理")
        keep(File(taixu, "flutter-cache-arm64"), "cache", "Flutter 安装资源", "由安装管理确认完成后处理")
        keep(File(rfs, "var/lib/apt/lists"), "cache", "APT 软件源索引", "apt update 下载的索引；由 apt 维护")
        keep(File(rfs, "tmp"), "logs", "临时文件 /tmp", "进程运行数据，不参与一键清理")
        keep(File(rfs, "var/tmp"), "logs", "持久临时文件 /var/tmp", "可能需要跨重启保留，不参与一键清理")
        rule(File(rfs, "var/log"), "logs", "系统日志 /var/log", logHint, StorageCleanup.OLD_LOG, StorageRiskLevel.SAFE, id)
        listOf(pathManager.taixuToolsDir(id), pathManager.taixuDataDir(id)).forEach { dir ->
            val isData = dir.name == "data"
            keep(dir, "plugins", if (isData) "插件数据（其他）" else "插件程序（其他）")
            children(dir).forEach { plugin ->
                keep(plugin, "plugins", "${plugin.name} · ${if (isData) "数据与模型" else "程序"}", "请通过插件功能卸载或重置，以维护引用和注册表一致性")
            }
        }
        listOf(File(taixu, "toolchains"), pathManager.taixuRuntimesDir(id), File(taixu, "compat"), File(rfs, "opt")).forEach { dir ->
            children(dir).filter { it.name != "taixu" }.forEach { sdk ->
                keep(sdk, "toolchains", sdk.name, "开发套件或共享运行时；卸载前需检查插件和项目引用")
            }
        }
        listOf(".rustup", ".nvm", ".sdkman", ".pyenv", ".pub-cache", ".cargo", "go", ".m2", ".bun", ".deno").forEach {
            keep(File(home, it), "toolchains", "~/$it", "用户安装的语言环境或依赖，由对应工具管理")
        }
        keep(File(home, ".gradle/wrapper/dists"), "toolchains", "Gradle Wrapper 分发版", "含已解压运行组件和安装标记；按完整版本管理，不能仅删除其中的旧文件")
        keep(File(home, ".gradle/caches"), "cache", "Gradle 转换与其他缓存", "部分缓存含完整性元数据，由 Gradle 管理；下载依赖单独列出")
        keep(File(home, ".cache/yarn"), "cache", "Yarn 缓存", "可能包含已解压包及完整性标记，请通过 Yarn 管理")
        val dependencyHint = "仅删除超过 7 天且未修改的缓存文件；需要联网重新下载，离线构建可能受影响。请先停止终端、构建和服务"
        // 仅归档/下载缓存；不清理 pub 全局激活、npm npx 环境、Go 解压源码或 pnpm store。
        listOf(
            File(home, ".gradle/caches/modules-2/files-2.1") to "Gradle 下载依赖",
            File(home, ".cache/pip") to "Pip 下载缓存",
            File(home, ".npm/_cacache") to "NPM 下载缓存",
            File(home, ".cargo/registry/cache") to "Cargo 下载归档",
            File(home, "go/pkg/mod/cache/download") to "Go 下载缓存",
            File(rfs, "var/cache/apt/archives") to "APT 已下载软件包",
        ).forEach { (dir, name) ->
            rule(dir, "cache", name, dependencyHint, StorageCleanup.DEPENDENCY, StorageRiskLevel.CAUTION, id)
        }
    }
}

private typealias RuleSink = (File, String, String, String, StorageCleanup, StorageRiskLevel, String) -> Unit
