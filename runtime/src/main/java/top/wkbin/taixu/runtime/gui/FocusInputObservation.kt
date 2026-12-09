package top.wkbin.taixu.runtime.gui

/**
 * API 33+ 无障碍输入法回调状态机（净室移植自 dsh-Go `FocusInputObservation`）。
 *
 * 仅在内存中记录编辑框身份代次（`editorGeneration`）、选区修订号与组合态（Composition），
 * 用于识别两次回调之间焦点输入框是否已切换或失效，不构成授权凭证。
 */
internal class FocusInputObservation {
    enum class Composition { UNKNOWN, PRESENT }

    data class Editor(
        val packageName: String?,
        val fieldId: Int,
        val inputType: Int,
        val imeOptions: Int = 0,
        val windowId: Int? = null,
    )

    data class Snapshot(
        val editorGeneration: Long,
        val selectionRevision: Long,
        val editor: Editor,
        val selectionStart: Int,
        val selectionEnd: Int,
        val composition: Composition,
    )

    private var adapter: Any? = null
    private var generation = 0L
    private var current: Snapshot? = null

    @Synchronized
    fun replaceAdapter(): Any = Any().also {
        adapter = it
        current = null
    }

    @Synchronized
    fun retire() {
        adapter = null
        current = null
    }

    /** 即使无前置 onFinishInput，onStartInput 也会递增编辑框代次。 */
    @Synchronized
    fun start(token: Any, editor: Editor, start: Int, end: Int) {
        if (adapter !== token) return
        current = Snapshot(
            editorGeneration = ++generation,
            selectionRevision = 0L,
            editor = editor,
            selectionStart = start,
            selectionEnd = end,
            composition = Composition.UNKNOWN,
        )
    }

    @Synchronized
    fun finish(token: Any) {
        if (adapter === token) current = null
    }

    @Synchronized
    fun selection(
        token: Any,
        start: Int,
        end: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        if (adapter !== token) return
        val old = current ?: return
        val composition = if (candidatesStart >= 0 && candidatesEnd > candidatesStart) {
            Composition.PRESENT
        } else {
            Composition.UNKNOWN
        }
        current = old.copy(
            selectionRevision = old.selectionRevision + 1L,
            selectionStart = start,
            selectionEnd = end,
            composition = composition,
        )
    }

    @Synchronized
    fun isEditorCurrent(token: Any, snapshot: Snapshot): Boolean =
        adapter === token && current?.editorGeneration == snapshot.editorGeneration

    @Synchronized
    fun snapshot(): Snapshot? = current

    @Synchronized
    fun isCurrent(snapshot: Snapshot): Boolean = current === snapshot

    fun editorFor(
        packageName: String?,
        viewId: String?,
        windowId: Int,
        fieldName: (String, Int) -> String?,
    ): Editor? {
        val observed = snapshot() ?: return null
        val editor = observed.editor
        if (packageName == null ||
            editor.packageName != packageName ||
            editor.windowId != windowId ||
            viewId == null ||
            fieldName(packageName, editor.fieldId) != viewId
        ) {
            return null
        }
        return editor.takeIf {
            synchronized(this) { current?.editorGeneration == observed.editorGeneration }
        }
    }
}
