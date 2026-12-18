package top.wkbin.taixu.ui.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.session.InteractiveSessionControl
import top.wkbin.taixu.harness.session.MessageVariantService

/** 消息级多候选切换：只投影当前会话主线候选，切换串行化并校验会话未漂移。 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MessageVariantController(
    private val scope: CoroutineScope,
    private val harnessLoop: InteractiveSessionControl,
    private val service: MessageVariantService,
    private val notice: (Int) -> Unit,
) {
    private val switchMutex = Mutex()

    val messageVariants = combine(
        harnessLoop.currentSessionId,
        harnessLoop.messages,
        harnessLoop.running,
    ) { sessionId, messages, running -> Triple(sessionId, messages, running) }
        .distinctUntilChanged()
        .mapLatest { (sessionId, messages, running) ->
            // 生成期间不做候选投影：避免每个流式 token 触发全表查库，也避免切换器闪烁。
            if (running || sessionId.isBlank() || messages.isEmpty()) emptyMap()
            else try {
                service.switchers(sessionId, messages)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                emptyMap()
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun switchVariant(rootId: String) {
        val sessionId = harnessLoop.currentSessionId.value
        if (sessionId.isBlank()) return
        if (harnessLoop.running.value) {
            notice(R.string.chat_variant_switch_running)
            return
        }
        scope.launch {
            switchMutex.withLock {
                if (harnessLoop.currentSessionId.value != sessionId) return@withLock
                val target = try {
                    service.targetLeaf(sessionId, rootId)
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Exception) {
                    null
                }
                if (target == null) {
                    notice(R.string.chat_variant_switch_failed)
                    return@withLock
                }
                if (!harnessLoop.activateMessageVariant(target, sessionId)) {
                    notice(
                        if (harnessLoop.running.value) R.string.chat_variant_switch_running
                        else R.string.chat_variant_switch_failed,
                    )
                    return@withLock
                }
            }
        }
    }
}
