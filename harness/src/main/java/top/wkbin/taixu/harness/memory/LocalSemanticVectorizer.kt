package top.wkbin.taixu.harness.memory

import kotlin.math.sqrt

/**
 * 纯 Kotlin 零模型语义向量化器（256 维固定长度 L2 单位向量）：
 * - 拉丁词形归一化 + 字符 3-gram；
 * - CJK 字符 2-gram + 加权单字；
 * - 轻量中英双语概念桥接表，使“暗色主题”与“dark theme”投影到同一语义空间；
 * - 带符号特征哈希（Signed Feature Hashing），冲突对近似内积无偏。
 */
object LocalSemanticVectorizer {
    const val DIM: Int = 256
    const val PROVIDER_KEY: String = "local-hash-v1"
    private const val CONCEPT_PROJECTIONS: Int = 4

    fun embed(text: String): FloatArray {
        val vec = FloatArray(DIM)
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return vec

        val conceptCounts = HashMap<String, Int>()

        LATIN_WORD.findAll(trimmed).forEach { match ->
            val raw = match.value.lowercase()
            val stem = stemLatin(raw)
            addHashed(vec, "w:$stem", 1.4f)
            if (stem.length >= 4) {
                val padded = "#$stem#"
                for (i in 0..padded.length - 3) {
                    addHashed(vec, "g3:${padded.substring(i, i + 3)}", 0.55f)
                }
            }
            val matched = (CONCEPT_LEXICON[raw].orEmpty() + CONCEPT_LEXICON[stem].orEmpty()).distinct()
            for (concept in matched) {
                conceptCounts[concept] = (conceptCounts[concept] ?: 0) + 1
            }
        }

        CJK_SEGMENT.findAll(trimmed).forEach { match ->
            val seg = match.value
            for (ch in seg) {
                addHashed(vec, "c1:$ch", 0.45f)
            }
            for (i in 0 until seg.length - 1) {
                addHashed(vec, "c2:${seg.substring(i, i + 2)}", 1.0f)
            }
            for ((phrase, concepts) in CJK_CONCEPT_ENTRIES) {
                if (seg.contains(phrase)) {
                    for (concept in concepts) {
                        conceptCounts[concept] = (conceptCounts[concept] ?: 0) + 1
                    }
                }
            }
        }

        for ((concept, rawCount) in conceptCounts) {
            val hits = rawCount.coerceAtMost(3)
            val weight = 1.9f * (1.0f + 0.35f * (hits - 1))
            for (slot in 0 until CONCEPT_PROJECTIONS) {
                addHashed(vec, "sem:$concept#$slot", weight)
            }
        }

        return l2Normalize(vec)
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        val n = minOf(a.size, b.size)
        if (n == 0) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 0 until n) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom <= 1e-12) 0.0 else (dot / denom).coerceIn(-1.0, 1.0)
    }

    fun l2Normalize(vec: FloatArray): FloatArray {
        var sq = 0.0
        for (v in vec) sq += v.toDouble() * v.toDouble()
        val norm = sqrt(sq)
        if (norm <= 1e-12) return vec
        val inv = (1.0 / norm).toFloat()
        return FloatArray(vec.size) { idx -> vec[idx] * inv }
    }

    private fun stemLatin(word: String): String = when {
        word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 4 && word.endsWith("ed") -> word.dropLast(2)
        word.length > 4 && word.endsWith("es") -> word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }

    private fun addHashed(vec: FloatArray, token: String, weight: Float) {
        val h1 = murmur32(token, 0x9747b28c.toInt())
        val h2 = murmur32(token, 0x5bd1e995)
        val bucket = (h1 ushr 1) % DIM
        val sign = if ((h2 and 1) == 0) 1f else -1f
        vec[bucket] += sign * weight
    }

    private fun murmur32(text: String, seed: Int): Int {
        var h = seed
        for (i in text.indices) {
            var k = text[i].code
            k *= 0xcc9e2d51.toInt()
            k = Integer.rotateLeft(k, 15)
            k *= 0x1b873593
            h = h xor k
            h = Integer.rotateLeft(h, 13)
            h = h * 5 + 0xe6546b64.toInt()
        }
        h = h xor text.length
        h = h xor (h ushr 16)
        h *= 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt()
        h = h xor (h ushr 16)
        return h
    }

    private val LATIN_WORD = Regex("[A-Za-z0-9_]+")
    private val CJK_SEGMENT = Regex("[\\u3400-\\u9fff\\uf900-\\ufaff]+")

    private val CONCEPT_GROUPS: List<Pair<String, List<String>>> = listOf(
        "theme_dark" to listOf("dark", "night", "theme", "palette", "color", "oled", "暗色", "深色", "夜间", "主题", "配色"),
        "theme_light" to listOf("light", "day", "bright", "浅色", "亮色", "日间"),
        "ui_layout" to listOf("ui", "compose", "miuix", "screen", "layout", "sheet", "dialog", "界面", "布局", "弹窗", "面板"),
        "build_gradle" to listOf("build", "compile", "gradle", "apk", "aab", "bundle", "构建", "编译", "打包"),
        "test_verify" to listOf("test", "unit", "assert", "mock", "verify", "check", "测试", "单元测试", "验证", "校验"),
        "auth_token" to listOf("auth", "login", "token", "oauth", "cookie", "credential", "secret", "key", "认证", "登录", "令牌", "密钥", "密码", "凭证"),
        "network_proxy" to listOf("network", "http", "https", "proxy", "socket", "dns", "vpn", "url", "网络", "代理", "接口", "请求"),
        "storage_disk" to listOf("storage", "disk", "cache", "cleanup", "space", "size", "体积", "存储", "磁盘", "缓存", "清理", "占用"),
        "voice_audio" to listOf("voice", "audio", "vad", "mic", "microphone", "speech", "tts", "speak", "语音", "音频", "麦克风", "说话", "朗读"),
        "notice_inbox" to listOf("notice", "notification", "inbox", "toast", "push", "通知", "收件箱", "消息推送"),
        "reminder_alarm" to listOf("reminder", "alarm", "schedule", "timer", "cron", "提醒", "闹钟", "定时", "日程"),
        "database_sql" to listOf("database", "db", "room", "sql", "sqlite", "dao", "migration", "数据库", "表结构", "迁移"),
        "terminal_shell" to listOf("terminal", "pty", "shell", "bash", "zsh", "cli", "command", "终端", "命令行", "脚本"),
        "sandbox_root" to listOf("proot", "tawcroot", "rootfs", "ubuntu", "debian", "container", "sandbox", "root", "shizuku", "adb", "沙箱", "容器", "权限"),
        "memory_recall" to listOf("memory", "recall", "semantic", "embedding", "vector", "bm25", "rag", "记忆", "召回", "语义", "向量", "检索"),
        "error_crash" to listOf("error", "crash", "exception", "fail", "bug", "fix", "错误", "崩溃", "异常", "报错", "修复"),
        "file_path" to listOf("file", "path", "dir", "folder", "read", "write", "workspace", "文件", "路径", "目录", "工作区"),
        "git_repo" to listOf("git", "commit", "branch", "diff", "merge", "rebase", "push", "提交", "分支", "仓库"),
        "model_provider" to listOf("model", "llm", "provider", "openai", "claude", "gemini", "stream", "模型", "供应商", "流式"),
        "ocr_vision" to listOf("ocr", "vision", "screenshot", "image", "screen", "gui", "accessibility", "截图", "识别", "图片", "无障碍", "屏幕"),
        "pdf_document" to listOf("pdf", "document", "markdown", "render", "page", "文档", "分页", "渲染"),
        "pref_setting" to listOf("preference", "setting", "config", "toggle", "datastore", "设置", "配置", "偏好", "开关"),
        "perf_speed" to listOf("performance", "fast", "latency", "warmup", "preload", "性能", "延迟", "预热", "加速"),
        "language_zh" to listOf("chinese", "mandarin", "中文", "汉语"),
        "language_en" to listOf("english", "英文", "英语"),
        "code_style" to listOf("lint", "format", "refactor", "clean", "architecture", "架构", "重构", "规范"),
        "agent_plan" to listOf("agent", "plan", "tool", "mcp", "subagent", "workflow", "智能体", "计划", "工具", "工作流"),
        "package_mgr" to listOf("npm", "node", "python", "pip", "apt", "依赖", "安装包"),
        "user_pref" to listOf("prefer", "always", "never", "default", "style", "习惯", "默认", "偏好"),
    )

    private val CONCEPT_LEXICON: Map<String, List<String>> = buildMap<String, MutableList<String>> {
        for ((concept, terms) in CONCEPT_GROUPS) {
            for (term in terms) {
                if (term.all { it.code < 128 }) {
                    val lower = term.lowercase()
                    getOrPut(lower) { mutableListOf() }.add(concept)
                    val stemmed = stemLatin(lower)
                    if (stemmed != lower) {
                        getOrPut(stemmed) { mutableListOf() }.add(concept)
                    }
                }
            }
        }
    }

    private val CJK_CONCEPT_ENTRIES: List<Pair<String, List<String>>> = buildList {
        val map = linkedMapOf<String, MutableList<String>>()
        for ((concept, terms) in CONCEPT_GROUPS) {
            for (term in terms) {
                if (term.any { it.code >= 0x3400 }) {
                    map.getOrPut(term) { mutableListOf() }.add(concept)
                }
            }
        }
        map.forEach { (phrase, concepts) -> add(phrase to concepts) }
    }
}
