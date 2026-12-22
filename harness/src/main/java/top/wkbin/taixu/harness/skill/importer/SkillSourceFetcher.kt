package top.wkbin.taixu.harness.skill.importer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import top.wkbin.taixu.harness.webfetch.WebFetchNetworkGuard

/** 解析出的 GitHub 仓库来源引用。 */
data class GitHubSourceRef(
    val owner: String,
    val repo: String,
    val ref: String?,
    val path: String,
)

/** 从任意来源抓取并解包后的文件树及来源元数据。 */
data class FetchedSkillTree(
    val tree: Map<String, ByteArray>,
    val focus: String,
    val origin: SkillOriginMetadata,
)

/**
 * 多源技能抓取与安全解包器：
 * - GitHub（`owner/repo`、`owner/repo@ref`、`/tree/...`、`/blob/...`、`/archive/...`、`raw.githubusercontent.com`）
 * - 直链 HTTPS/HTTP（`.zip`、`.skill`、`.tar.gz`、`.md`、`.mdc`）
 * - 本地文件字节、粘贴文本与目录树
 *
 * 使用内置 ZIP + 轻量 USTAR tar.gz 解析器（无 commons-compress 依赖），
 * 并强制执行路径穿越（zip-slip）过滤与体积/条目上限。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
class SkillSourceFetcher(
    private val httpClient: OkHttpClient,
    private val apiBaseUrl: String = "https://api.github.com",
    private val codeloadBaseUrl: String = "https://codeload.github.com",
    private val allowPrivateForTest: Boolean = false,
) {
    private val safeClient: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(WebFetchNetworkGuard.SafePublicDns(httpClient.dns, allowPrivateForTest))
        .build()
    /** 抓取链接或 GitHub 短引用；无法识别抛 [IllegalArgumentException]，网络或格式错误抛 [IOException]。 */
    fun fetch(
        source: String,
        nowMs: Long = System.currentTimeMillis(),
        kind: String? = null,
    ): FetchedSkillTree {
        val trimmed = source.trim()
        parseGitHubRef(trimmed)?.let { return fetchGitHub(it, nowMs, kind) }
        require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            "Unsupported skill source: $trimmed"
        }
        val bytes = download(trimmed, MAX_DOWNLOAD)
        val fileName = trimmed.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        return fromBytes(fileName, bytes, nowMs, kind ?: SkillOriginMetadata.KIND_URL, url = trimmed)
    }

    /** 从字节内容构建文件树：自动识别 ZIP/`.skill` 与 `.tar.gz`，否则按单份 Markdown/MDC 处理。 */
    fun fromBytes(
        name: String,
        bytes: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
        kind: String = SkillOriginMetadata.KIND_FILE,
        url: String? = null,
    ): FetchedSkillTree {
        val unpacked = unpackArchive(bytes)
        val tree = unpacked ?: mapOf(
            (name.takeIf { it.endsWith(".md", true) || it.endsWith(".mdc", true) } ?: SkillImportCandidate.SKILL_FILE) to bytes,
        )
        return FetchedSkillTree(
            tree = tree,
            focus = "",
            origin = SkillOriginMetadata(kind = kind, url = url ?: name, importedAt = nowMs),
        )
    }

    /** 从粘贴的纯文本构建单文件技能树。 */
    fun fromText(
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        kind: String = SkillOriginMetadata.KIND_PASTE,
    ): FetchedSkillTree = FetchedSkillTree(
        tree = mapOf(SkillImportCandidate.SKILL_FILE to text.toByteArray(Charsets.UTF_8)),
        focus = "",
        origin = SkillOriginMetadata(kind = kind, importedAt = nowMs),
    )

    /** 从本地目录映射构建安全文件树。 */
    fun fromFolder(
        name: String,
        files: Map<String, ByteArray>,
        nowMs: Long = System.currentTimeMillis(),
    ): FetchedSkillTree = FetchedSkillTree(
        tree = files.filterKeys(SkillTree::isSafePath),
        focus = "",
        origin = SkillOriginMetadata(kind = SkillOriginMetadata.KIND_FOLDER, url = name, importedAt = nowMs),
    )

    private fun fetchGitHub(gh: GitHubSourceRef, nowMs: Long, kind: String?): FetchedSkillTree {
        require(gh.ref == null || isSafeGitRef(gh.ref)) { "Invalid GitHub ref: ${gh.ref}" }
        val ref = gh.ref ?: runCatching { defaultBranch(gh.owner, gh.repo) }.getOrNull()?.takeIf(::isSafeGitRef)
        val commit = runCatching { commitOf(gh.owner, gh.repo, ref ?: "HEAD") }.getOrNull()
        val target = commit ?: ref ?: "HEAD"
        require(isSafeGitRef(target)) { "Invalid GitHub target ref: $target" }
        val zipBytes = download("${codeloadBaseUrl.trimEnd('/')}/${gh.owner}/${gh.repo}/zip/$target", MAX_DOWNLOAD)
        val unpacked = unpackArchive(zipBytes) ?: throw IOException("Downloaded GitHub archive is not a zip file")
        val stripped = stripSingleRootDir(unpacked)
        val focus = gh.path.trim('/').let { p ->
            if (p.substringAfterLast('/').equals(SkillImportCandidate.SKILL_FILE, ignoreCase = true)) {
                p.substringBeforeLast('/', "")
            } else {
                p
            }
        }
        return FetchedSkillTree(
            tree = stripped,
            focus = focus,
            origin = SkillOriginMetadata(
                kind = kind ?: SkillOriginMetadata.KIND_GITHUB,
                url = "https://github.com/${gh.owner}/${gh.repo}",
                ref = ref,
                commit = commit,
                importedAt = nowMs,
            ),
        )
    }

    private fun defaultBranch(owner: String, repo: String): String {
        val raw = get("${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo", "application/vnd.github+json", 256L * 1024L)
        val obj = Json.parseToJsonElement(raw.decodeToString()) as JsonObject
        return (obj["default_branch"] as? JsonPrimitive)?.contentOrNull ?: throw IOException("Missing default_branch")
    }

    private fun commitOf(owner: String, repo: String, ref: String): String {
        val sha = get("${apiBaseUrl.trimEnd('/')}/repos/$owner/$repo/commits/$ref", "application/vnd.github.sha", 1024L)
            .decodeToString()
            .trim()
        return sha.takeIf { SHA_40.matches(it) } ?: throw IOException("Invalid commit SHA")
    }

    private fun download(url: String, limit: Long): ByteArray = get(url, null, limit)

    private fun get(url: String, accept: String?, limit: Long): ByteArray {
        var currentUrl = WebFetchNetworkGuard.parseAndValidateHttpUrl(url, allowPrivateForTest)
        for (hop in 0..MAX_REDIRECTS) {
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "TaiXu")
                .apply { accept?.let { header("Accept", it) } }
                .build()
            safeClient.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    val location = response.header("Location") ?: throw IOException("Redirect without Location")
                    if (hop == MAX_REDIRECTS) throw IOException("Too many redirects")
                    currentUrl = WebFetchNetworkGuard.resolveRedirect(currentUrl, location, allowPrivateForTest)
                    return@use
                }
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val source = response.body.source()
                if (source.request(limit + 1)) throw IOException("Download exceeds limit ($limit bytes)")
                return source.readByteArray()
            }
        }
        throw IOException("Too many redirects")
    }

    companion object {
        const val MAX_DOWNLOAD: Long = 32L shl 20
        const val MAX_UNPACKED: Long = 32L shl 20
        const val MAX_ENTRIES: Int = 4_000
        private const val MAX_REDIRECTS: Int = 5

        private val SHA_40 = Regex("[0-9a-f]{40}")
        private val GIT_REF_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]{0,127}$")
        private val OWNER_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$")
        private val REPO_REGEX = Regex("^[A-Za-z0-9_.-]{1,100}$")
        private val OWNER_REPO = Regex("([A-Za-z0-9][A-Za-z0-9-]{0,38})/([A-Za-z0-9_.-]{1,100}?)(?:\\.git)?(?:@(\\S+))?")
        private val SKIP_DIRS = setOf("node_modules", ".git", "__pycache__", ".venv", "venv")

        internal fun isSafeGitRef(ref: String): Boolean =
            GIT_REF_REGEX.matches(ref) && ".." !in ref && "//" !in ref && !ref.endsWith('/')

        /** 解析 GitHub 来源引用；非 GitHub 来源或含路径穿越的 ref 返回 `null`。 */
        fun parseGitHubRef(source: String): GitHubSourceRef? {
            val s = source.trim().removeSuffix("/")
            OWNER_REPO.matchEntire(s)?.let { m ->
                val repo = m.groupValues[2]
                val ref = m.groupValues[3].ifEmpty { null }
                if (repo == "." || repo == ".." || (ref != null && !isSafeGitRef(ref))) return null
                return GitHubSourceRef(m.groupValues[1], repo, ref, "")
            }
            val stripped = s.removePrefix("https://").removePrefix("http://").removePrefix("www.")
            val parts = stripped.substringBefore('?').substringBefore('#').split('/')
            val parsed = when (parts.firstOrNull()) {
                "github.com" -> {
                    if (parts.size < 3) return null
                    val repo = parts[2].removeSuffix(".git")
                    val mode = parts.getOrNull(3)
                    val isHttp = s.startsWith("https://") || s.startsWith("http://")
                    val sub = parts.drop(4)
                    when {
                        mode == "tree" || mode == "blob" ->
                            GitHubSourceRef(parts[1], repo, parts.getOrNull(4), parts.drop(5).joinToString("/"))
                        mode == "archive" -> {
                            val refPart = sub.drop(if (sub.firstOrNull() == "refs") 2 else 0).joinToString("/")
                                .removeSuffix(".zip").removeSuffix(".tar.gz").ifEmpty { null }
                            GitHubSourceRef(parts[1], repo, refPart, "")
                        }
                        isHttp && mode == "releases" &&
                            (sub.firstOrNull() == "download" || sub.take(2) == listOf("latest", "download")) -> null
                        else -> GitHubSourceRef(parts[1], repo, null, "")
                    }
                }
                "raw.githubusercontent.com" -> {
                    if (parts.size < 5) return null
                    val isRefs = parts[3] == "refs"
                    val ref = if (isRefs) parts.getOrNull(5) else parts[3]
                    val path = parts.drop(if (isRefs) 6 else 4).joinToString("/")
                    GitHubSourceRef(parts[1], parts[2], ref, path)
                }
                else -> null
            } ?: return null
            if (!OWNER_REGEX.matches(parsed.owner) || !REPO_REGEX.matches(parsed.repo) ||
                parsed.repo == "." || parsed.repo == ".." || (parsed.ref != null && !isSafeGitRef(parsed.ref))
            ) return null
            return parsed
        }

        /** 按魔数解包 ZIP（含 `.skill`）或 `.tar.gz`；不是压缩包返回 `null`。 */
        fun unpackArchive(bytes: ByteArray): Map<String, ByteArray>? = when {
            bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() -> unzip(bytes)
            bytes.size > 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte() ->
                GZIPInputStream(ByteArrayInputStream(bytes)).use(::untar)
            else -> null
        }

        /** 剥离 GitHub 压缩包外层的单层根目录（如 `repo-<sha>/`）。 */
        fun stripSingleRootDir(tree: Map<String, ByteArray>): Map<String, ByteArray> {
            val first = tree.keys.firstOrNull()?.substringBefore('/', "") ?: return tree
            if (first.isEmpty() || tree.keys.any { !it.startsWith("$first/") }) return tree
            return tree.mapKeys { it.key.removePrefix("$first/") }
        }

        private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
            val out = LinkedHashMap<String, ByteArray>()
            var total = 0L
            var seenEntries = 0
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (++seenEntries > MAX_ENTRIES) throw IOException("Archive contains too many entries")
                    if (entry.isDirectory) {
                        // ZipEntry.isDirectory 仅检查末尾 `/`，恶意条目 "bomb/" 仍须计入解压上限。
                        total += discardLimited(zis, MAX_UNPACKED - total)
                        continue
                    }
                    val name = entry.name.replace('\\', '/').removePrefix("./")
                    if (!SkillTree.isSafePath(name) || name.split('/').any { it in SKIP_DIRS } || name.startsWith("__MACOSX/")) {
                        // 跳过条目同样计入解压总量，防止解压炸弹绕过。
                        total += discardLimited(zis, MAX_UNPACKED - total)
                        continue
                    }
                    val data = readLimited(zis, MAX_UNPACKED - total)
                    total += data.size
                    out[name] = data
                }
            }
            return out
        }

        /** 轻量 POSIX/USTAR tar 读取器，仅提取普通文件并严格计数全部条目与解压字节上限。 */
        private fun untar(input: InputStream): Map<String, ByteArray> {
            val out = LinkedHashMap<String, ByteArray>()
            val header = ByteArray(512)
            var total = 0L
            var seenEntries = 0
            var zeroBlocks = 0
            while (true) {
                val read = readFully(input, header)
                if (read == 0) break
                if (read < 512) throw IOException("Truncated tar header")
                if (header.all { it == 0.toByte() }) {
                    if (++zeroBlocks >= 2) break
                    continue
                }
                zeroBlocks = 0
                if (++seenEntries > MAX_ENTRIES) throw IOException("Archive contains too many entries")
                val rawName = cString(header, 0, 100)
                val prefix = cString(header, 345, 155)
                val fullName = (if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName)
                    .replace('\\', '/').removePrefix("./")
                val sizeStr = cString(header, 124, 12).trim()
                val size = if (sizeStr.isEmpty()) 0L else runCatching { sizeStr.toLong(8) }.getOrElse {
                    throw IOException("Invalid tar entry size")
                }
                if (size < 0L || size > MAX_UNPACKED - total) throw IOException("Tar entry exceeds unpacked limit")
                total += size
                val typeFlag = header[156].toInt().toChar()
                val isRegular = typeFlag == '0' || typeFlag == '\u0000'
                val padding = ((512L - (size % 512L)) % 512L)
                if (isRegular && SkillTree.isSafePath(fullName) && fullName.split('/').none { it in SKIP_DIRS }) {
                    out[fullName] = readExact(input, size)
                } else {
                    skipFully(input, size)
                }
                skipFully(input, padding)
            }
            return out
        }

        private fun cString(buf: ByteArray, offset: Int, maxLen: Int): String {
            var end = offset
            val limit = minOf(buf.size, offset + maxLen)
            while (end < limit && buf[end] != 0.toByte()) end++
            return String(buf, offset, end - offset, Charsets.UTF_8)
        }

        private fun readFully(input: InputStream, buf: ByteArray): Int {
            var offset = 0
            while (offset < buf.size) {
                val n = input.read(buf, offset, buf.size - offset)
                if (n < 0) return offset
                offset += n
            }
            return offset
        }

        private fun readExact(input: InputStream, count: Long): ByteArray {
            val out = ByteArrayOutputStream(count.toInt())
            val buf = ByteArray(16 * 1024)
            var remaining = count
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) throw IOException("Truncated tar entry body")
                out.write(buf, 0, n)
                remaining -= n
            }
            return out.toByteArray()
        }

        private fun skipFully(input: InputStream, count: Long) {
            var remaining = count
            val discard = ByteArray(8 * 1024)
            while (remaining > 0) {
                val skipped = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (skipped < 0) throw IOException("Unexpected EOF skipping tar padding")
                remaining -= skipped
            }
        }

        private fun discardLimited(input: InputStream, left: Long): Long {
            val chunk = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                total += n
                if (total > left) throw IOException("Archive exceeds unpacked limit")
            }
            return total
        }

        private fun readLimited(input: InputStream, left: Long): ByteArray {
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                total += n
                if (total > left) throw IOException("Archive exceeds unpacked limit")
                buf.write(chunk, 0, n)
            }
            return buf.toByteArray()
        }
    }
}
