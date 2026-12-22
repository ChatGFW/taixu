package top.wkbin.taixu.harness.skill.importer

/** 目标 PRoot 沙箱发行版包管理器类型。 */
enum class SandboxDistroFamily {
    DEBIAN_APT,
    ALPINE_APK,
}

/**
 * 技能沙箱依赖静态扫描器：检查脚本（shebang / Python import / `requirements.txt` /
 * `package.json` / JS import/require）与 Markdown 代码块中的命令，输出依赖清单与幂等安装脚本。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
object SkillDependencyScanner {
    private const val PYTHON = "/usr/bin/python3"
    private const val NODE = "/usr/bin/node"
    private const val BASH = "/bin/bash"
    private const val SH = "/bin/sh"
    const val NODE_PREFIX = "/opt/taixu"

    /** 根据扩展名与前 200 字节 shebang 推断脚本解释器；非脚本返回 `null`。 */
    fun detectInterpreter(relPath: String, bytes: ByteArray): String? {
        val ext = relPath.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val shebang = bytes.copyOf(minOf(bytes.size, 200))
            .decodeToString()
            .lineSequence()
            .firstOrNull()
            ?.takeIf { it.startsWith("#!") }
            .orEmpty()
        return when {
            ext == "py" -> PYTHON
            ext == "js" || ext == "mjs" || ext == "cjs" -> NODE
            ext == "bash" -> BASH
            ext == "sh" -> if ("bash" in shebang) BASH else SH
            shebang.isEmpty() -> null
            "python" in shebang -> PYTHON
            "node" in shebang -> NODE
            "bash" in shebang -> BASH
            shebang.endsWith("/sh") || shebang.endsWith(" sh") -> SH
            else -> null
        }
    }

    /** 扫描技能正文与附带文件，返回分类后的依赖报告。 */
    fun scan(
        markdown: String,
        files: Map<String, ByteArray>,
        mcpServers: List<String> = emptyList(),
    ): SkillDependencyReport {
        val filtered = files.filterKeys { rel -> rel.split('/').none { it == "node_modules" || it == "__pycache__" } }
        val scriptPairs = filtered.mapNotNull { (rel, bytes) -> detectInterpreter(rel, bytes)?.let { rel to it } }
        val interpreters = scriptPairs.map { it.second }.toSet()

        val sysPkgs = linkedSetOf<String>()
        val pyPkgs = linkedSetOf<String>()
        val npmPkgs = linkedSetOf<String>()
        if (BASH in interpreters) sysPkgs += "bash"

        val localPy = filtered.keys.flatMap { k ->
            val parts = k.split('/')
            listOf(parts.last().removeSuffix(".py")) + parts.dropLast(1)
        }.toSet()

        for ((rel, bytes) in filtered) {
            val text by lazy { bytes.decodeToString() }
            val name = rel.substringAfterLast('/').lowercase()
            when {
                name == "requirements.txt" -> text.lines()
                    .map { it.substringBefore('#').trim() }
                    .filter { isValidPythonPackage(it) }
                    .forEach { pyPkgs += it }
                name == "package.json" -> {
                    val depsBlock = text.substringAfter("\"dependencies\"", "").substringBefore('}')
                    PKG_DEPS.findAll(depsBlock).map { it.groupValues[1] }.filter(::isValidNpmPackage).forEach { npmPkgs += it }
                }
                rel.endsWith(".py") -> PY_IMPORT.findAll(text).map { it.groupValues[1] }
                    .filter { it !in PY_STDLIB && it !in localPy }
                    .map { mod -> "${PIP_NAMES[mod] ?: mod}=$mod" }
                    .filter(::isValidPythonPackage)
                    .forEach { pyPkgs += it }
                rel.endsWith(".js") || rel.endsWith(".mjs") || rel.endsWith(".cjs") -> JS_IMPORT.findAll(text)
                    .map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                    .filter { !it.startsWith(".") && !it.startsWith("/") && !it.startsWith("node:") }
                    .map { if (it.startsWith("@")) it.split('/').take(2).joinToString("/") else it.substringBefore('/') }
                    .filter { it !in NODE_BUILTINS && isValidNpmPackage(it) }
                    .forEach { npmPkgs += it }
            }
            when {
                detectInterpreter(rel, bytes) != null -> scanCommands(text, sysPkgs, pyPkgs, npmPkgs)
                rel.endsWith(".md", ignoreCase = true) -> scanCommands(extractCode(text), sysPkgs, pyPkgs, npmPkgs)
            }
        }
        scanCommands(extractCode(markdown), sysPkgs, pyPkgs, npmPkgs)

        val dedupedPy = deduplicatePythonPackages(pyPkgs)
        val combinedNeeds = buildList {
            sysPkgs.forEach { add("sys:$it") }
            dedupedPy.forEach { add("py:$it") }
            npmPkgs.forEach { add("npm:$it") }
        }
        val scripts = scriptPairs.sortedBy { it.first }.map { (rel, interp) ->
            SkillScriptEntry(file = rel, interpreter = interp, needs = combinedNeeds)
        }
        return SkillDependencyReport(
            scripts = scripts,
            systemPackages = sysPkgs.toList(),
            pythonPackages = dedupedPy,
            npmPackages = npmPkgs.toList(),
            mcpServers = mcpServers.distinct(),
        )
    }

    /** 生成幂等 POSIX shell 安装脚本：严格校验包名白名单并强制 `--` 参数分隔（防御 `.taixu-origin.json` 篡改）。 */
    fun generateInstallScript(
        report: SkillDependencyReport,
        distro: SandboxDistroFamily = SandboxDistroFamily.DEBIAN_APT,
    ): String = buildString {
        appendLine("set -e")
        if (report.systemPackages.isNotEmpty()) {
            report.systemPackages.forEach { require(isValidSystemPackage(it)) { "Invalid system package: $it" } }
            val pkgs = report.systemPackages.joinToString(" ", transform = ::shellQuote)
            when (distro) {
                SandboxDistroFamily.DEBIAN_APT -> {
                    appendLine("apt-get update -qq >/dev/null 2>&1 || true")
                    appendLine("DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends -- $pkgs")
                }
                SandboxDistroFamily.ALPINE_APK -> {
                    appendLine("apk update -q >/dev/null 2>&1 || true")
                    appendLine("apk add -q -- $pkgs")
                }
            }
        }
        if (report.pythonPackages.isNotEmpty()) {
            appendLine("export PIP_DISABLE_PIP_VERSION_CHECK=1 PIP_BREAK_SYSTEM_PACKAGES=1")
            val specs = report.pythonPackages.joinToString(" ") { spec ->
                require(isValidPythonPackage(spec)) { "Invalid python package: $spec" }
                val pip = if ('=' in spec && !hasVersionOperator(spec)) spec.substringBefore('=') else spec
                shellQuote(pip)
            }
            appendLine("python3 -m pip install -q -- $specs")
        }
        if (report.npmPackages.isNotEmpty()) {
            report.npmPackages.forEach { require(isValidNpmPackage(it)) { "Invalid npm package: $it" } }
            val pkgs = report.npmPackages.joinToString(" ", transform = ::shellQuote)
            appendLine("mkdir -p $NODE_PREFIX")
            appendLine("npm install --prefix $NODE_PREFIX --no-audit --no-fund --silent -- $pkgs")
        }
    }

    internal fun isValidSystemPackage(pkg: String): Boolean = SYS_PKG_REGEX.matches(pkg)

    internal fun isValidPythonPackage(spec: String): Boolean {
        if (spec.isBlank() || spec.startsWith("-") || "://" in spec || '/' in spec || '\\' in spec || '@' in spec) return false
        val pipPart = if ('=' in spec && !hasVersionOperator(spec)) {
            val importName = spec.substringAfter('=')
            if (!PY_IMPORT_NAME_REGEX.matches(importName)) return false
            spec.substringBefore('=')
        } else spec
        if (pipPart.startsWith("-") || pipPart.startsWith("file:") || pipPart.startsWith("git+")) return false
        return PIP_SPEC_REGEX.matches(pipPart)
    }

    internal fun isValidNpmPackage(pkg: String): Boolean =
        pkg.isNotBlank() && !pkg.startsWith("-") && ':' !in pkg && (NPM_UNSCOPED_REGEX.matches(pkg) || NPM_SCOPED_REGEX.matches(pkg))

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun hasVersionOperator(spec: String): Boolean =
        listOf("==", ">=", "<=", "~=", "!=").any { it in spec }

    private fun pipBase(spec: String): String =
        spec.split('<', '>', '=', '!', '~', ';', '[', ' ').first().trim()

    private fun deduplicatePythonPackages(raw: Set<String>): List<String> {
        val groups = raw.groupBy { pipBase(it).lowercase() }
        return groups.values.map { same ->
            same.firstOrNull { '=' in it && !hasVersionOperator(it) } ?: same.first()
        }
    }

    /** 仅提取 Markdown 围栏代码块与行内反引号片段，避免散文误报依赖。 */
    private fun extractCode(md: String): String = buildString {
        var inFence = false
        for (line in md.lines()) {
            if (line.trimStart().startsWith("```")) {
                inFence = !inFence
                continue
            }
            if (inFence) appendLine(line) else INLINE_CODE.findAll(line).forEach { appendLine(it.groupValues[1]) }
        }
    }

    private fun scanCommands(
        text: String,
        sysPkgs: MutableSet<String>,
        pyPkgs: MutableSet<String>,
        npmPkgs: MutableSet<String>,
    ) {
        for ((cmd, pkg) in COMMAND_PACKAGES) {
            if (Regex("(?<![\\w/.-])" + Regex.escape(cmd) + "(?![\\w-])").containsMatchIn(text)) {
                if (pkg.startsWith("py:")) pyPkgs += pkg.removePrefix("py:")
                else sysPkgs += pkg.removePrefix("sys:")
            }
        }
        PIP_INSTALL.findAll(text).flatMap { filterArgs(it.groupValues[1], PIP_VALUE_OPTIONS) }
            .filter(::isValidPythonPackage)
            .forEach { pyPkgs += it }
        NPM_INSTALL.findAll(text).flatMap { filterArgs(it.groupValues[1], NPM_VALUE_OPTIONS) }
            .filter(::isValidNpmPackage)
            .forEach { npmPkgs += it }
    }

    private fun filterArgs(text: String, valueOptions: Set<String>): List<String> {
        val out = mutableListOf<String>()
        var skip = false
        for (token in text.split(Regex("\\s+"))) {
            if (token.startsWith("#")) break
            if (skip) skip = false
            else if (token in valueOptions) skip = true
            else out += token
        }
        return out
    }

    private val PY_IMPORT = Regex("(?m)^[ \\t]*(?:from[ \\t]+|import[ \\t]+)([A-Za-z_]\\w*)")
    private val INLINE_CODE = Regex("`([^`]+)`")
    private val JS_IMPORT = Regex("(?:require\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)|(?:^|\\s)(?:import|export)\\s[^'\"]*?from\\s*['\"]([^'\"]+)['\"])")
    private val PKG_DEPS = Regex("\"(@?[a-z0-9][\\w./-]*)\"\\s*:")
    private val PIP_INSTALL = Regex("pip3?[ \\t]+install[ \\t]+([^\\n`&|;]+)")
    private val NPM_INSTALL = Regex("npm[ \\t]+(?:install|i)[ \\t]+(?:-g[ \\t]+)?([^\\n`&|;]+)")
    private val SYS_PKG_REGEX = Regex("^[a-z0-9][a-z0-9+._-]{0,63}$")
    private val PY_IMPORT_NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    private val PIP_SPEC_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9._-]{0,62}[A-Za-z0-9])?(?:\\[[A-Za-z0-9_,.-]{1,64}\\])?(?:(?:==|>=|<=|~=|!=|>|<)[A-Za-z0-9.*+_!-]{1,40}(?:,(?:==|>=|<=|~=|!=|>|<)[A-Za-z0-9.*+_!-]{1,40})*)?$")
    private val NPM_UNSCOPED_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,213}$")
    private val NPM_SCOPED_REGEX = Regex("^@[a-z0-9][a-z0-9._-]{0,100}/[a-z0-9][a-z0-9._-]{0,100}$")
    private val PIP_VALUE_OPTIONS = setOf("-r", "--requirement", "-c", "--constraint", "-e", "--editable", "-i", "--index-url", "--extra-index-url", "-t", "--target", "--prefix")
    private val NPM_VALUE_OPTIONS = setOf("--prefix", "-w", "--workspace", "--omit", "--loglevel", "--tag", "--registry")

    private val COMMAND_PACKAGES = listOf(
        "soffice" to "sys:libreoffice", "libreoffice" to "sys:libreoffice", "pandoc" to "sys:pandoc",
        "ffmpeg" to "sys:ffmpeg", "ffprobe" to "sys:ffmpeg", "tesseract" to "sys:tesseract-ocr",
        "qpdf" to "sys:qpdf", "magick" to "sys:imagemagick", "sqlite3" to "sys:sqlite3",
        "wkhtmltopdf" to "sys:wkhtmltopdf", "ghostscript" to "sys:ghostscript", "yt-dlp" to "sys:yt-dlp",
        "exiftool" to "sys:exiftool", "rsvg-convert" to "sys:librsvg2-bin", "markitdown" to "py:markitdown",
        "bash" to "sys:bash",
    )

    private val PIP_NAMES = mapOf(
        "PIL" to "pillow", "cv2" to "opencv-python-headless", "yaml" to "pyyaml", "docx" to "python-docx",
        "pptx" to "python-pptx", "bs4" to "beautifulsoup4", "sklearn" to "scikit-learn", "fitz" to "pymupdf",
        "dateutil" to "python-dateutil", "Crypto" to "pycryptodome", "dotenv" to "python-dotenv",
        "magic" to "python-magic", "fpdf" to "fpdf2", "jwt" to "pyjwt", "attr" to "attrs",
        "skimage" to "scikit-image", "serial" to "pyserial", "usb" to "pyusb",
    )

    private val NODE_BUILTINS = setOf(
        "fs", "path", "os", "url", "util", "child_process", "crypto", "http", "https", "stream",
        "events", "zlib", "buffer", "readline", "assert", "net", "tls", "dns", "timers", "process", "vm",
    )

    private val PY_STDLIB = setOf(
        "__future__", "__main__", "abc", "argparse", "array", "ast", "asyncio", "base64", "binascii",
        "bisect", "builtins", "bz2", "calendar", "codecs", "collections", "concurrent", "configparser",
        "contextlib", "copy", "csv", "ctypes", "dataclasses", "datetime", "decimal", "difflib", "dis",
        "email", "enum", "errno", "fcntl", "fnmatch", "fractions", "functools", "gc", "glob", "gzip",
        "hashlib", "heapq", "hmac", "html", "http", "importlib", "inspect", "io", "ipaddress", "itertools",
        "json", "keyword", "locale", "logging", "lzma", "math", "mimetypes", "multiprocessing", "numbers",
        "operator", "os", "pathlib", "pickle", "platform", "pprint", "queue", "random", "re", "resource",
        "secrets", "select", "selectors", "shlex", "shutil", "signal", "socket", "sqlite3", "ssl", "stat",
        "statistics", "string", "struct", "subprocess", "sys", "tarfile", "tempfile", "textwrap", "threading",
        "time", "timeit", "traceback", "types", "typing", "typing_extensions", "unittest", "urllib", "uuid",
        "warnings", "weakref", "xml", "zipfile", "zlib", "zoneinfo", "tomllib", "pip", "setuptools",
    )
}
