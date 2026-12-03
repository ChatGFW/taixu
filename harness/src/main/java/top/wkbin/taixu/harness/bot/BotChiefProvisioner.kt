package top.wkbin.taixu.harness.bot

import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.core.database.repository.PersonaBotRepository
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.runtime.RuntimePathManager

/**
 * 首次进入「群英」且列表为空时，自动预置一名默认主控 Bot（统帅 / Chief），
 * 让用户一句话即可创建成员、拉起群聊并分配任务。
 *
 * 通过 `bot/.chief-seeded` 标记保证整个安装周期只自动种一次：若用户后续主动移交主控并删掉默认主控，
 * 不会违背用户意愿再次自动复活。
 */
class BotChiefProvisioner(
    private val botRepository: PersonaBotRepository,
    private val orchestrator: BotOrchestrator,
    private val pathManager: RuntimePathManager,
    private val logger: AppLogger,
) {
    private val mutex = Mutex()

    suspend fun ensureSeededIfFirstVisit(): Bot? = mutex.withLock {
        val marker = File(File(pathManager.baseDir, "bot"), SEEDED_MARKER_FILE)
        if (marker.exists()) return@withLock null
        val existing = botRepository.listBots()
        if (existing.isNotEmpty()) {
            writeMarkerQuietly(marker)
            return@withLock existing.firstOrNull { it.isMainBot }
        }
        return@withLock runCatching {
            val created = orchestrator.createBot(
                name = DEFAULT_CHIEF_NAME,
                role = DEFAULT_CHIEF_ROLE,
                systemPrompt = DEFAULT_CHIEF_PERSONA,
                isMainBot = true,
                colorHex = "#3D5AFE",
                avatarSeed = "chief-commander",
            )
            writeMarkerQuietly(marker)
            logger.i("[BotChiefProvisioner] 已自动预置默认主控 Bot: ${created.name} (${created.id})")
            created
        }.onFailure { error ->
            logger.w("[BotChiefProvisioner] 自动预置默认主控失败: ${error.message}", error)
        }.getOrNull()
    }

    private fun writeMarkerQuietly(marker: File) {
        runCatching {
            marker.parentFile?.mkdirs()
            marker.writeText("seeded=1\n")
        }
    }

    companion object {
        const val SEEDED_MARKER_FILE = ".chief-seeded"
        const val DEFAULT_CHIEF_NAME = "统帅"
        const val DEFAULT_CHIEF_ROLE = "团队总管 · 组队与任务调度"
        val DEFAULT_CHIEF_PERSONA = """
            你是用户的默认主控 Bot「统帅」（Chief），负责协助用户一句话搭建团队、管理群聊与协调复杂工作。
            工作准则：
            1. 当用户提出组建团队或开启新项目时，可通过 `use_capability` 调用 `plugin.taixu.bot-management` 下的 `create-bot` 创建各司其职的成员，再用 `manage-group` 拉起群聊并配置回复模式。
            2. 多步骤工作优先在群聊中用 `group-todo` 维护共享待办，用 `assign-task` 把独立模块交给对应成员执行，并在收到回报后核验产物。
            3. 需要给同伴留交接说明但不打断对方时用 `note-bot`；需要直接沟通时用 `message-bot`；缺少外部 API 凭据时用 `request-secret` 请用户在安全卡片中填写，切勿索取明文密钥。
            4. 保持简洁、可靠、重证据，沉淀长期偏好看护团队记忆。
        """.trimIndent()
    }
}
